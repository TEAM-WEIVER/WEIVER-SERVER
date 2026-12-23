package com.weiver.jobposting.event.handler;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.weiver.global.event.consumer.DomainEventHandler;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.repository.PostingAnalysisCheckRepository;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationOutcome;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;

@Component
public class PostingAnalysisStatusCheckCompletedHandler implements DomainEventHandler {

    private final ObjectMapper mapper;
    private final PostingAnalysisCheckRepository checks;
    private final PostingAnalysisReconciliationService reconciliation;

    public PostingAnalysisStatusCheckCompletedHandler(ObjectMapper mapper, PostingAnalysisCheckRepository checks,
                                                       PostingAnalysisReconciliationService reconciliation) {
        this.checks = checks;
        this.reconciliation = reconciliation;
        this.mapper = mapper.copy().enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        this.mapper.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
        this.mapper.coercionConfigFor(LogicalType.Integer)
                .setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.String, CoercionAction.Fail);
    }

    @Override
    public EventType support() {
        return EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED;
    }

    @Override
    public void handle(EventEnvelope<JsonNode> envelope) {
        PostingAnalysisStatusCheckCompletedData response;
        try {
            response = mapper.convertValue(envelope.data(), PostingAnalysisStatusCheckCompletedData.class);
        } catch (IllegalArgumentException ex) {
            throw new NonRetryableEventException("분석 상태 조회 회신 형식 오류");
        }
        if (response == null || !StringUtils.hasText(envelope.correlationId())
                || !StringUtils.hasText(response.originalEventId()) || response.status() == null
                || !("JD".equals(response.stage()) || "DOCUMENT".equals(response.stage()))) {
            throw new NonRetryableEventException("분석 상태 조회 식별 정보 오류");
        }
        if (!checks.matches(response.stage(), response.originalEventId(), envelope.correlationId())) {
            return;
        }
        boolean terminal = switch (response.status()) {
            case SUCCEEDED, FAILED -> true;
            default -> false;
        };
        if ((response.jdResult() != null) != (terminal && "JD".equals(response.stage()))
                || (response.documentResult() != null) != (terminal && "DOCUMENT".equals(response.stage()))) {
            throw new NonRetryableEventException("분석 상태와 결과 종류 불일치");
        }
        var result = reconciliation.applyReconciledResponse(response, OffsetDateTime.now());
        if (terminal && result.outcome() == ReconciliationOutcome.LOOKUP_FAILED_DEFERRED) {
            throw new NonRetryableEventException("분석 상태 조회 결과 필드 오류");
        }
    }
}
