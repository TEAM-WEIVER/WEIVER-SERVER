package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.OffsetDateTime;

/**
 * [계약 초안 · AI 미합의] 지연된 공고별 분석 시도의 처리 상태를 원 요청 event_id 기준으로 AI에 대조 요청하는 payload.
 *
 * <p>실제 EventType·RabbitMQ 토폴로지에는 연결하지 않으며, AI 측과 대조 방식(이벤트/조회)을 합의한 뒤 정식 계약으로 전환한다.
 */
public record PostingAnalysisStatusCheckRequestedData(
        @JsonProperty("original_event_id") String originalEventId,
        @JsonProperty("stage") String stage,
        @JsonProperty("applicant_id") Long applicantId,
        @JsonProperty("posting_public_id") String postingPublicId,
        @JsonProperty("jd_version") int jdVersion,
        @JsonProperty("submission_version") Integer submissionVersion,
        @JsonProperty("requested_at") OffsetDateTime requestedAt
) {
}
