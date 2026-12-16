package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;

/**
 * 공고별 지원 서류 분석 완료(POSTING_DOCUMENT_ANALYSIS_COMPLETED) data. 성공과 실패를 같은 이벤트로 받는다.
 *
 * <p>봉투의 correlation_id가 요청 event_id다. job·role·portfolio_status·portfolio_issue·error는 원문 그대로 저장한다.
 */
public record PostingDocumentAnalysisCompletedData(
        @JsonProperty("applicant_id") Long applicantId,
        @JsonProperty("posting_public_id") String postingPublicId,
        @JsonProperty("jd_version") Integer jdVersion,
        @JsonProperty("submission_version") Integer submissionVersion,
        Outcome outcome,
        Failure error,
        @JsonProperty("jd_status") JdStatus jdStatus,
        String job,
        String role,
        @JsonProperty("portfolio_status") String portfolioStatus,
        @JsonProperty("portfolio_issue") String portfolioIssue
) {
    public enum Outcome { SUCCEEDED, FAILED }

    public record Failure(String stage, String code) {
    }
}
