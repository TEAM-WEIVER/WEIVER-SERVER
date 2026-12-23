package com.weiver.applicant.service;

import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.response.AwardDetailResponseDTO;
import com.weiver.applicant.dto.response.CertificateDetailResponseDTO;
import com.weiver.applicant.dto.response.EducationDetailResponseDTO;
import com.weiver.applicant.dto.response.WorkExperienceDetailResponseDTO;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 이력서 항목(학력·경력·자격증·수상) 한 칸 단위 추가·수정·삭제.
 *
 * <p>항목은 항상 {@code itemId AND resume}로 찾는다. 없거나 다른 이력서 소속이면 종류별 NOT_FOUND(404)로 답해
 * 남의 항목 존재 여부를 드러내지 않는다. 마스터 추가는 마스터를 지연 생성하고, 마스터 수정·삭제는 마스터를 만들지 않는다.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ResumeItemService {

    private final ResumeService resumeService;
    private final ApplicantProvider applicantProvider;
    private final EducationRepository educationRepository;
    private final WorkExperienceRepository workExperienceRepository;
    private final CertificateRepository certificateRepository;
    private final AwardRepository awardRepository;

    // ===================== 학력 =====================

    public EducationDetailResponseDTO addEducation(ResumeScope scope, EducationItemRequestDTO request) {
        Education education = educationRepository.save(Education.create(resumeForAdd(scope), request));
        return EducationDetailResponseDTO.from(education);
    }

    public EducationDetailResponseDTO updateEducation(ResumeScope scope, Long educationId, EducationItemRequestDTO request) {
        Education education = findEducation(scope, educationId);
        education.update(request);
        return EducationDetailResponseDTO.from(education);
    }

    public void deleteEducation(ResumeScope scope, Long educationId) {
        Education education = findEducation(scope, educationId);
        Resume resume = education.getResume();
        educationRepository.delete(education);
        if (!educationRepository.existsByResume(resume)) {
            resume.markIncomplete();
        }
    }

    private Education findEducation(ResumeScope scope, Long educationId) {
        Resume resume = resumeForEdit(scope, ErrorCode.EDUCATION_NOT_FOUND);
        return educationRepository.findByEducationIdAndResume(educationId, resume)
                .orElseThrow(() -> new BusinessException(ErrorCode.EDUCATION_NOT_FOUND));
    }

    // ===================== 경력 =====================

    public WorkExperienceDetailResponseDTO addExperience(ResumeScope scope, WorkExperienceItemRequestDTO request) {
        Resume resume = resumeForAdd(scope);
        WorkExperience experience = workExperienceRepository.save(WorkExperience.create(resume, request));
        resume.markCareerAdded();
        return WorkExperienceDetailResponseDTO.fromResume(experience);
    }

    public WorkExperienceDetailResponseDTO updateExperience(ResumeScope scope, Long experienceId,
                                                            WorkExperienceItemRequestDTO request) {
        WorkExperience experience = findExperience(scope, experienceId);
        experience.update(request);
        return WorkExperienceDetailResponseDTO.fromResume(experience);
    }

    public void deleteExperience(ResumeScope scope, Long experienceId) {
        workExperienceRepository.delete(findExperience(scope, experienceId));
    }

    private WorkExperience findExperience(ResumeScope scope, Long experienceId) {
        Resume resume = resumeForEdit(scope, ErrorCode.EXPERIENCE_NOT_FOUND);
        return workExperienceRepository.findByExperienceIdAndResume(experienceId, resume)
                .orElseThrow(() -> new BusinessException(ErrorCode.EXPERIENCE_NOT_FOUND));
    }

    // ===================== 자격증 =====================

    public CertificateDetailResponseDTO addCertificate(ResumeScope scope, CertificateItemRequestDTO request) {
        Resume resume = resumeForAdd(scope);
        Certificate certificate = certificateRepository.save(Certificate.create(resume, request));
        resume.markCertificateAdded();
        return CertificateDetailResponseDTO.from(certificate);
    }

    public CertificateDetailResponseDTO updateCertificate(ResumeScope scope, Long certificateId,
                                                          CertificateItemRequestDTO request) {
        Certificate certificate = findCertificate(scope, certificateId);
        certificate.update(request);
        return CertificateDetailResponseDTO.from(certificate);
    }

    public void deleteCertificate(ResumeScope scope, Long certificateId) {
        certificateRepository.delete(findCertificate(scope, certificateId));
    }

    private Certificate findCertificate(ResumeScope scope, Long certificateId) {
        Resume resume = resumeForEdit(scope, ErrorCode.CERTIFICATION_NOT_FOUND);
        return certificateRepository.findByCertificateIdAndResume(certificateId, resume)
                .orElseThrow(() -> new BusinessException(ErrorCode.CERTIFICATION_NOT_FOUND));
    }

    // ===================== 수상 =====================

    public AwardDetailResponseDTO addAward(ResumeScope scope, AwardItemRequestDTO request) {
        Resume resume = resumeForAdd(scope);
        Award award = awardRepository.save(Award.create(resume, request));
        resume.markAwardAdded();
        return AwardDetailResponseDTO.from(award);
    }

    public AwardDetailResponseDTO updateAward(ResumeScope scope, Long awardId, AwardItemRequestDTO request) {
        Award award = findAward(scope, awardId);
        award.update(request);
        return AwardDetailResponseDTO.from(award);
    }

    public void deleteAward(ResumeScope scope, Long awardId) {
        awardRepository.delete(findAward(scope, awardId));
    }

    private Award findAward(ResumeScope scope, Long awardId) {
        Resume resume = resumeForEdit(scope, ErrorCode.AWARD_NOT_FOUND);
        return awardRepository.findByAwardIdAndResume(awardId, resume)
                .orElseThrow(() -> new BusinessException(ErrorCode.AWARD_NOT_FOUND));
    }

    // ===================== 이력서 해석 =====================

    /** 추가 대상. 마스터는 지연 생성, 공고별은 소유 공고의 이력서가 있어야 한다(없으면 RESUME_NOT_FOUND). */
    private Resume resumeForAdd(ResumeScope scope) {
        if (scope.isMaster()) {
            return resumeService.getOrCreateMaster(applicantProvider.findByPublicId(scope.applicantPublicId()));
        }
        return resumeService.requireApplicationResumeForUpdate(scope.applicantPublicId(), scope.postingPublicId());
    }

    /** 수정·삭제 대상. 마스터가 없으면 만들지 않고 그 항목이 없는 것으로 답한다. */
    private Resume resumeForEdit(ResumeScope scope, ErrorCode itemNotFound) {
        if (scope.isMaster()) {
            return resumeService.findMasterForUpdate(applicantProvider.findByPublicId(scope.applicantPublicId()))
                    .orElseThrow(() -> new BusinessException(itemNotFound));
        }
        return resumeService.requireApplicationResumeForUpdate(scope.applicantPublicId(), scope.postingPublicId());
    }
}
