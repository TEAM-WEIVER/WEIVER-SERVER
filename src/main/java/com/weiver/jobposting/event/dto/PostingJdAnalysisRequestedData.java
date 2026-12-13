package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.jobposting.event.PostingJdInput;

public record PostingJdAnalysisRequestedData(
        @JsonProperty("applicant_id") Long applicantId,
        @JsonProperty("posting_public_id") String postingPublicId,
        @JsonProperty("company_name") String companyName,
        @JsonProperty("position_name") String positionName,
        String description
) {
    public static PostingJdAnalysisRequestedData from(PostingJdInput input) {
        return new PostingJdAnalysisRequestedData(input.applicantId(), input.postingPublicId(),
                input.companyName(), input.positionName(), input.description());
    }
}
