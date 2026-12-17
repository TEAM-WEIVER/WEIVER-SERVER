package com.weiver.jobposting.service;

import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingCreatedResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingNoteResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingUpdatedResponseDTO;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ApplicantJobPostingService {

    private final ApplicantJobPostingRepository repository;

    private final ApplicantProvider applicantProvider;
    private final PostingEditLockService editLock;

    @Transactional
    public ApplicantJobPostingCreatedResponseDTO create(String applicantPublicId, ApplicantJobPostingRequestDTO request) {
        // 분석은 '분석하기'(PostingAnalysisRequestService)에서만 요청한다(#265).
        ApplicantJobPosting posting = repository.save(
                request.toEntity(applicantProvider.findByPublicId(applicantPublicId)));
        return new ApplicantJobPostingCreatedResponseDTO(posting.getPublicId());
    }

    @Transactional
    public ApplicantJobPostingUpdatedResponseDTO update(
            String applicantPublicId, String postingPublicId, ApplicantJobPostingUpdateRequestDTO request) {
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        editLock.requirePostingEditable(posting);
        posting.update(
                request.companyName() == null ? posting.getCompanyName() : request.companyName(),
                request.positionName() == null ? posting.getPositionName() : request.positionName(),
                request.description() == null ? posting.getDescription() : request.description(),
                request.urlProvided() ? request.url() : posting.getUrl());
        return new ApplicantJobPostingUpdatedResponseDTO(posting.getPublicId(), posting.getJdVersion());
    }

    public List<ApplicantJobPostingResponseDTO> list(String applicantPublicId) {
        return repository.findAllByApplicant_PublicIdAndApplicant_DeletedFalseOrderByJobPostingIdDesc(applicantPublicId)
                .stream()
                .map(ApplicantJobPostingResponseDTO::from)
                .toList();
    }

    public ApplicantJobPostingResponseDTO detail(String applicantPublicId, String postingPublicId) {
        return ApplicantJobPostingResponseDTO.from(requireOwnedPosting(applicantPublicId, postingPublicId));
    }

    /** 본인 공고의 노트. 저장한 노트가 없으면 note가 null이다. */
    public ApplicantJobPostingNoteResponseDTO getNote(String applicantPublicId, String postingPublicId) {
        return ApplicantJobPostingNoteResponseDTO.from(requireOwnedPosting(applicantPublicId, postingPublicId));
    }

    /** 본인 공고의 노트를 통째로 바꾼다. 비어 있으면 노트를 지운다. */
    @Transactional
    public ApplicantJobPostingNoteResponseDTO updateNote(
            String applicantPublicId, String postingPublicId, ApplicantJobPostingNoteRequestDTO request) {
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        posting.updateNote(request.note());
        return ApplicantJobPostingNoteResponseDTO.from(posting);
    }

    public ApplicantJobPosting requireOwnedPosting(String applicantPublicId, String postingPublicId) {
        return repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ApplicantJobPosting requireOwnedPostingForUpdate(String applicantPublicId, String postingPublicId) {
        // 일반 조회로 먼저 읽으면 잠금 대기 전에 읽은 값이 영속성 컨텍스트에 남을 수 있다.
        return repository.findOwnedForUpdate(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    /**
     * 공고별 지원 서류(이력서·자기소개서·제출) 쓰기용. 공고 행을 잠근 뒤 분석 상태로 편집 가능 여부를 검사하고 공고를 돌려준다.
     * 분석 진행 중이면 POSTING_ANALYSIS_IN_PROGRESS, 서류 분석 최초 성공이 있으면 POSTING_DOCUMENTS_LOCKED다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApplicantJobPosting requireOwnedPostingForDocumentEdit(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        editLock.requireDocumentsEditable(posting);
        return posting;
    }
}
