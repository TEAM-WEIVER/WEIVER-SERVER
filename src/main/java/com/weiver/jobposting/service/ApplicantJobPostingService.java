package com.weiver.jobposting.service;

import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingCreatedResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingNoteResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingResponseDTO;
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

    @Transactional
    public ApplicantJobPostingCreatedResponseDTO create(String applicantPublicId, ApplicantJobPostingRequestDTO request) {
        ApplicantJobPosting posting = repository.save(
                request.toEntity(applicantProvider.findByPublicId(applicantPublicId)));
        return new ApplicantJobPostingCreatedResponseDTO(posting.getPublicId());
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
        ApplicantJobPosting posting = requireOwnedPosting(applicantPublicId, postingPublicId);
        posting.updateNote(request.note());
        return ApplicantJobPostingNoteResponseDTO.from(posting);
    }

    public ApplicantJobPosting requireOwnedPosting(String applicantPublicId, String postingPublicId) {
        return repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ApplicantJobPosting requireOwnedPostingForUpdate(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = requireOwnedPosting(applicantPublicId, postingPublicId);
        return repository.findLockedByJobPostingId(posting.getJobPostingId())
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

}
