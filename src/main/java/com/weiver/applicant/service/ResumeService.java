package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.ResumeProgressRequestDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.ResumeRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.applicant.type.ResumeType;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 이력서 헤더(마스터·공고별)의 조회·생성을 맡는다. 항목 단위 쓰기는 {@link ResumeItemService}가 한다.
 *
 * <p>마스터는 첫 항목 쓰기 때 지연 생성하고(조회는 행을 만들지 않는다), 공고별 이력서는 공고당 1벌이다.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ResumeService {

    private final ResumeRepository resumeRepository;
    private final ApplicantProvider applicantProvider;
    private final ApplicantJobPostingService applicantJobPostingService;
    private final EducationRepository educationRepository;
    private final WorkExperienceRepository workExperienceRepository;
    private final CertificateRepository certificateRepository;
    private final AwardRepository awardRepository;

    /** 내 마스터 이력서. 없으면 행을 만들지 않고 빈 응답을 돌려준다. */
    @Transactional(readOnly = true)
    public ResumeResponseDTO getMasterResume(String applicantPublicId) {
        Applicant applicant = applicantProvider.findByPublicId(applicantPublicId);
        return findMaster(applicant)
                .map(this::toResponse)
                .orElseGet(ResumeResponseDTO::emptyMaster);
    }

    /**
     * 마스터의 '해당 없음'과 작성 완료를 통째로 저장한다(#276). 마스터가 없으면 만든다.
     * 항목이 있는 섹션을 '해당 없음'으로 바꾸면 RESUME_SECTION_NOT_EMPTY, 학력 없이 완료하면 RESUME_INCOMPLETE다.
     */
    public ResumeResponseDTO updateMasterProgress(String applicantPublicId, ResumeProgressRequestDTO request) {
        Resume master = getOrCreateMaster(applicantProvider.findByPublicId(applicantPublicId));
        if ((request.noCareerHistory() && workExperienceRepository.existsByResume(master))
                || (request.noCertificateHistory() && certificateRepository.existsByResume(master))
                || (request.noAwardHistory() && awardRepository.existsByResume(master))) {
            throw new BusinessException(ErrorCode.RESUME_SECTION_NOT_EMPTY);
        }
        if (request.completed() && !educationRepository.existsByResume(master)) {
            throw new BusinessException(ErrorCode.RESUME_INCOMPLETE);
        }
        master.updateProgress(request.noCareerHistory(), request.noCertificateHistory(), request.noAwardHistory(),
                request.completed());
        return toResponse(master);
    }

    @Transactional(readOnly = true)
    public Optional<Resume> findMaster(Applicant applicant) {
        return resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER);
    }

    /** 마스터를 바꾸거나 복사하기 전에 부른다. 같은 마스터의 다른 쓰기가 끝날 때까지 기다린다. */
    public Optional<Resume> findMasterForUpdate(Applicant applicant) {
        return resumeRepository.findMasterForUpdate(applicant);
    }

    /**
     * 쓰기용으로 잠근 마스터를 돌려주고, 없으면 만든다. 동시 생성은 유일 제약 충돌을 ON CONFLICT DO NOTHING으로 흡수한 뒤 재조회하므로
     * 같은 트랜잭션이 중단되지 않고 모두 같은 마스터를 받는다.
     */
    public Resume getOrCreateMaster(Applicant applicant) {
        return findMasterForUpdate(applicant).orElseGet(() -> {
            resumeRepository.insertMasterIfAbsent(applicant.getApplicantId(), LocalDateTime.now());
            // 삽입했거나 다른 트랜잭션이 커밋한 행이 있으므로 비어 있을 수 없다(비어 있으면 불변식 위반).
            return findMasterForUpdate(applicant)
                    .orElseThrow(() -> new IllegalStateException("master resume missing after insert"));
        });
    }

    /**
     * #234용 조회 계약. 공고가 없거나 남의 것이면 JOB_POSTING_NOT_FOUND, 공고별 이력서가 없으면 RESUME_NOT_FOUND.
     * 리포트 화면이 지원서 경력을 여기서 읽으므로 삭제한 공고도 허용한다(#277). 쓰기에는 쓰지 않는다.
     */
    @Transactional(readOnly = true)
    public Resume requireApplicationResume(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = applicantJobPostingService.requireOwnedPostingIncludingDeleted(
                applicantPublicId, postingPublicId);
        return resumeRepository.findByJobPosting(posting)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESUME_NOT_FOUND));
    }

    /** 이미 소유권을 확인한 공고의 공고별 이력서. 없으면 빈 값이다(서류 제출의 누락 판정용). */
    @Transactional(readOnly = true)
    public Optional<Resume> findApplicationResume(ApplicantJobPosting posting) {
        return resumeRepository.findByJobPosting(posting);
    }

    /**
     * 공고별 이력서 항목 쓰기용. 공고 행을 먼저 잠가 같은 공고의 서류 제출·분석 요청과 직렬화하고, 분석 진행 중이거나
     * 서류 분석이 완료된 공고면 거부한다. 자기소개서·포트폴리오 쓰기와 같은 순서(공고 행 → 하위 행)로 잠근다.
     */
    public Resume requireApplicationResumeForUpdate(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = applicantJobPostingService.requireOwnedPostingForDocumentEdit(
                applicantPublicId, postingPublicId);
        return resumeRepository.findByJobPosting(posting)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESUME_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public ResumeResponseDTO getApplicationResume(String applicantPublicId, String postingPublicId) {
        return toResponse(requireApplicationResume(applicantPublicId, postingPublicId));
    }

    /**
     * 공고별 이력서를 만든다. MASTER면 같은 트랜잭션에서 마스터 항목을 새 PK로 복사하므로 복사 중 실패하면 헤더도 롤백된다.
     * 마스터가 없으면 항목 없이 만들고 마스터는 만들지 않는다. 항목 쓰기와 같이 공고 행을 잠그고 편집 잠금을 검사한다.
     */
    public ResumeResponseDTO createApplicationResume(String applicantPublicId, String postingPublicId,
                                                     ResumeCreateRequestDTO request) {
        ApplicantJobPosting posting = applicantJobPostingService.requireOwnedPostingForDocumentEdit(
                applicantPublicId, postingPublicId);
        if (resumeRepository.existsByJobPosting(posting)) {
            throw new BusinessException(ErrorCode.RESUME_ALREADY_EXISTS);
        }
        Resume resume = saveApplicationResume(Resume.application(posting.getApplicant(), posting));
        if (request.source() == ResumeSource.MASTER) {
            findMasterForUpdate(posting.getApplicant()).ifPresent(master -> {
                copyItems(master, resume);
                resume.copyNoHistoryFrom(master);
            });
        }
        return toResponse(resume);
    }

    /** 사전 확인을 지나친 동시 생성의 패자는 job_posting_id 유일 제약 위반을 409로 받는다. */
    private Resume saveApplicationResume(Resume resume) {
        try {
            return resumeRepository.saveAndFlush(resume);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(ErrorCode.RESUME_ALREADY_EXISTS);
        }
    }

    /** 원본 PK 순서대로 복사해 복사본의 상대 순서를 원본과 같게 둔다. */
    private void copyItems(Resume source, Resume target) {
        educationRepository.saveAll(educationRepository.findAllByResumeOrderByEducationIdAsc(source).stream()
                .map(education -> education.copyTo(target)).toList());
        workExperienceRepository.saveAll(workExperienceRepository.findAllByResumeOrderByStartDateDesc(source).stream()
                .sorted(Comparator.comparing(WorkExperience::getExperienceId,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .map(experience -> experience.copyTo(target)).toList());
        certificateRepository.saveAll(certificateRepository.findAllByResumeOrderByCertificateIdAsc(source).stream()
                .map(certificate -> certificate.copyTo(target)).toList());
        awardRepository.saveAll(awardRepository.findAllByResumeOrderByAwardIdAsc(source).stream()
                .map(award -> award.copyTo(target)).toList());
    }

    private ResumeResponseDTO toResponse(Resume resume) {
        List<Education> educations = educationRepository.findAllByResumeOrderByEducationIdAsc(resume);
        List<WorkExperience> workExperiences = workExperienceRepository.findAllByResumeOrderByStartDateDesc(resume);
        List<Certificate> certificates = certificateRepository.findAllByResumeOrderByCertificateIdAsc(resume);
        List<Award> awards = awardRepository.findAllByResumeOrderByAwardIdAsc(resume);
        return ResumeResponseDTO.of(resume, educations, workExperiences, certificates, awards);
    }
}
