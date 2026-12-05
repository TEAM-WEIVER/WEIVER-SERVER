package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.domain.ApplicantJobPosting;

public record ApplicantJobPostingResponseDTO(
        String postingPublicId,
        String companyName,
        String positionName,
        String description,
        String url
) {
    public static ApplicantJobPostingResponseDTO from(ApplicantJobPosting posting) {
        return new ApplicantJobPostingResponseDTO(posting.getPublicId(), posting.getCompanyName(),
                posting.getPositionName(), posting.getDescription(), posting.getUrl());
    }
}
