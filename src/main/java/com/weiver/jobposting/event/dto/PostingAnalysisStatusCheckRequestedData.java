package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.OffsetDateTime;

/**
 * 지연된 공고별 분석 시도의 처리 상태를 원 요청 event_id 기준으로 AI에 대조 요청하는 payload.
 *
 * <p>조회 요청마다 새 event_id를 사용한다. original_event_id로 기존 결과만 조회하며 재분석하지 않는다.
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
