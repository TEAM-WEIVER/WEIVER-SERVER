package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.interview.domain.InterviewSession;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.UUID;

@Schema(description = "면접 세션 상세")
public record InterviewSessionDetailResponseDTO(
        @Schema(description = "면접 세션 ID", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("interview_session_id")
        UUID interviewSessionId,

        @Schema(description = "면접을 시작한 지원 공고의 공개 ID. 공고 연결 이전에 만든 세션은 null", nullable = true,
                example = "0f8fad5b-d9cb-469f-a165-70867728950e")
        @JsonProperty("posting_public_id")
        String postingPublicId,

        @Schema(description = "면접 세션 상태 원문(InterviewSessionStatus 이름)", example = "REPORT_COMPLETED")
        @JsonProperty("status")
        String status,

        @Schema(description = "면접 시작 시각(세션 생성 시각)", example = "2026-12-06T10:00:00")
        @JsonProperty("started_at")
        LocalDateTime startedAt,

        @Schema(description = "이 세션의 상세 리포트. 리포트 행이 없으면 null", nullable = true)
        @JsonProperty("report")
        InterviewSessionReportResponseDTO report
) {
    public static InterviewSessionDetailResponseDTO of(InterviewSession session, InterviewSessionReportResponseDTO report) {
        return new InterviewSessionDetailResponseDTO(
                session.getInterviewSessionId(),
                session.getJobPosting() == null ? null : session.getJobPosting().getPublicId(),
                session.getSessionStatus().name(),
                session.getCreateTime(),
                report);
    }
}
