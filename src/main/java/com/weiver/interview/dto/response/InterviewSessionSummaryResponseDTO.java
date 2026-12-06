package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.interview.domain.InterviewSession;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.UUID;

@Schema(description = "공고별 면접 세션 목록 항목")
public record InterviewSessionSummaryResponseDTO(
        @Schema(description = "면접 세션 ID", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("interview_session_id")
        UUID interviewSessionId,

        @Schema(description = "면접 시작 시각(세션 생성 시각)", example = "2026-12-06T10:00:00")
        @JsonProperty("started_at")
        LocalDateTime startedAt,

        @Schema(description = "면접 세션 상태 원문(InterviewSessionStatus 이름)", example = "REPORT_COMPLETED")
        @JsonProperty("status")
        String status
) {
    public static InterviewSessionSummaryResponseDTO from(InterviewSession session) {
        return new InterviewSessionSummaryResponseDTO(
                session.getInterviewSessionId(),
                session.getCreateTime(),
                session.getSessionStatus().name());
    }
}
