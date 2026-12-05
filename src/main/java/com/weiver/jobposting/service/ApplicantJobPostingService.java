package com.weiver.jobposting.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ApplicantJobPostingService {

    private final ApplicantJobPostingRepository repository;

    public ApplicantJobPosting requireOwnedPosting(String applicantPublicId, String postingPublicId) {
        return repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }
}
