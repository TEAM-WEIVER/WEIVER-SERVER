package com.weiver.jobposting.service;

import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingCreatedResponseDTO;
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
