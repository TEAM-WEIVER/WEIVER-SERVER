package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "역량 리포트 목록 항목(공고당 하나)")
public record InterviewReportSummaryResponseDTO(
        @Schema(description = "지원 공고 공개 ID", example = "0f8fad5b-d9cb-469f-a165-70867728950e")
        @JsonProperty("posting_public_id")
        String postingPublicId,

        @Schema(description = "회사명", example = "카카오페이")
        @JsonProperty("company_name")
        String companyName,

        @Schema(description = "포지션명", example = "AI 서비스 기획")
        @JsonProperty("position_name")
        String positionName,

        @Schema(description = "이 공고에서 리포트가 나온 면접 세션 수", example = "2")
        @JsonProperty("interview_count")
        int interviewCount,

        @Schema(description = "리포트가 있는 세션 중 가장 최근에 시작한 세션 ID. 리포트 상세 조회에 쓴다",
                example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("latest_interview_session_id")
        UUID latestInterviewSessionId
) {
    public static InterviewReportSummaryResponseDTO of(
            ApplicantJobPosting posting, int interviewCount, UUID latestInterviewSessionId) {
        return new InterviewReportSummaryResponseDTO(
                posting.getPublicId(),
                posting.getCompanyName(),
                posting.getPositionName(),
                interviewCount,
                latestInterviewSessionId);
    }
}
