package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * [계약 초안 · AI 미합의] 원 요청 event_id 기준 AI 처리 상태 및 저장 결과 대조 회신 payload.
 *
 * <p>AI가 이미 성공 결과를 보관하고 있으면 {@link LookupStatus#SUCCEEDED}와 함께 기존 완료 결과 DTO를 돌려주어
 * 재분석 없이 기존 결과를 재사용할 수 있게 한다.
 */
public record PostingAnalysisStatusCheckCompletedData(
        @JsonProperty("original_event_id") String originalEventId,
        @JsonProperty("stage") String stage,
        @JsonProperty("status") LookupStatus status,
        @JsonProperty("jd_result") PostingJdAnalysisCompletedData jdResult,
        @JsonProperty("document_result") PostingDocumentAnalysisCompletedData documentResult,
        @JsonProperty("failure_reason") String failureReason
) {

    public enum LookupStatus {
        /** AI가 해당 원 요청의 성공 결과를 저장해 두고 있다(재분석 없이 재사용). */
        SUCCEEDED,
        /** AI가 해당 원 요청을 여전히 큐 대기 또는 처리 중이다(중복 요청 차단, 잠금 유지). */
        IN_PROGRESS,
        /** AI가 해당 원 요청의 실패를 확정했다(사용자 재시도 허용). */
        FAILED,
        /** AI 저장소에서 해당 원 요청 기록을 찾지 못했다(큐 잔류 가능성을 고려해 정책 플래그에 따라 보류 또는 실패 확정). */
        NOT_FOUND,
        /** 대조 호출 자체가 실패·무응답이거나 아직 외부 계약이 연결되지 않았다(실패 확정·잠금 해제 금지). */
        LOOKUP_UNAVAILABLE
    }

    public static PostingAnalysisStatusCheckCompletedData inProgress(String originalEventId, String stage) {
        return new PostingAnalysisStatusCheckCompletedData(
                originalEventId, stage, LookupStatus.IN_PROGRESS, null, null, null);
    }

    public static PostingAnalysisStatusCheckCompletedData jdOutcome(
            String originalEventId, LookupStatus status, PostingJdAnalysisCompletedData jdResult) {
        return new PostingAnalysisStatusCheckCompletedData(
                originalEventId, "JD", status, jdResult, null, null);
    }

    public static PostingAnalysisStatusCheckCompletedData documentOutcome(
            String originalEventId, LookupStatus status, PostingDocumentAnalysisCompletedData documentResult) {
        return new PostingAnalysisStatusCheckCompletedData(
                originalEventId, "DOCUMENT", status, null, documentResult, null);
    }

    public static PostingAnalysisStatusCheckCompletedData notFound(String originalEventId, String stage) {
        return new PostingAnalysisStatusCheckCompletedData(
                originalEventId, stage, LookupStatus.NOT_FOUND, null, null, null);
    }

    public static PostingAnalysisStatusCheckCompletedData unavailable(
            String originalEventId, String stage, String failureReason) {
        return new PostingAnalysisStatusCheckCompletedData(
                originalEventId, stage, LookupStatus.LOOKUP_UNAVAILABLE, null, null, failureReason);
    }
}
