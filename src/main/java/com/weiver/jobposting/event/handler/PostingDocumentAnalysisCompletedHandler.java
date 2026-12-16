package com.weiver.jobposting.event.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.weiver.global.event.consumer.DomainEventHandler;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Outcome;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Set;

/**
 * 공고별 지원 서류 분석 완료(POSTING_DOCUMENT_ANALYSIS_COMPLETED) 수신. 형식 오류는 DLQ로 보내고, 반영 판단은 서비스가 한다.
 *
 * <p>상위 리스너가 예외 전체를 기록하므로 예외 메시지에 원문을 넣지 않고 원인 예외도 전달하지 않는다.
 */
@Component
public class PostingDocumentAnalysisCompletedHandler implements DomainEventHandler {

    // 엔티티 컬럼 길이(posting_document_analyses)와 같다.
    private static final int JOB_ROLE_MAX = 50;
    private static final int PORTFOLIO_STATUS_MAX = 30;
    private static final int PORTFOLIO_ISSUE_MAX = 50;
    private static final int ERROR_FIELD_MAX = 50;

    private static final Set<String> OUTCOMES = Set.of("SUCCEEDED", "FAILED");
    private static final Set<String> JD_STATUSES = Set.of("OK", "INSUFFICIENT");
    private static final Set<String> PORTFOLIO_STATUSES = Set.of("pdf", "none", "unavailable");

    private final ObjectMapper mapper;
    private final PostingDocumentAnalysisResultService service;

    public PostingDocumentAnalysisCompletedHandler(ObjectMapper mapper, PostingDocumentAnalysisResultService service) {
        this.service = service;
        // 다른 이벤트나 HTTP의 변환 규칙은 유지한다.
        this.mapper = mapper.copy();
        this.mapper.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
        this.mapper.coercionConfigFor(LogicalType.Integer)
                .setCoercion(CoercionInputShape.String, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
    }

    @Override
    public EventType support() {
        return EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED;
    }

    @Override
    public void handle(EventEnvelope<JsonNode> envelope) {
        JsonNode payload = envelope.data();
        if (!StringUtils.hasText(envelope.correlationId()) || payload == null || !payload.isObject()) {
            throw new NonRetryableEventException("공고 서류 분석 회신의 correlation_id 또는 data 누락");
        }
        if (!isLong(payload.path("applicant_id")) || !isInt(payload.path("jd_version"))
                || !isInt(payload.path("submission_version"))) {
            throw new NonRetryableEventException("공고 서류 분석 회신의 식별 정보 오류");
        }
        // enum 순번·소문자·숫자 문자열을 정상 상태로 해석하지 않는다.
        if (!isOneOf(payload.path("outcome"), OUTCOMES)
                || !isNullOrOneOf(payload.path("jd_status"), JD_STATUSES)
                || !isNullOrOneOf(payload.path("portfolio_status"), PORTFOLIO_STATUSES)) {
            throw new NonRetryableEventException("공고 서류 분석 회신의 상태값 오류");
        }
        PostingDocumentAnalysisCompletedData data;
        try {
            data = mapper.convertValue(payload, PostingDocumentAnalysisCompletedData.class);
        } catch (IllegalArgumentException ex) {
            // 원인 예외에는 원문이 포함될 수 있어 전달하지 않는다.
            throw new NonRetryableEventException("공고 서류 분석 회신의 필드 형식 오류");
        }
        if (!StringUtils.hasText(data.postingPublicId())) {
            throw new NonRetryableEventException("공고 서류 분석 회신의 공고 ID 누락");
        }
        if (tooLong(data.job(), JOB_ROLE_MAX) || tooLong(data.role(), JOB_ROLE_MAX)
                || tooLong(data.portfolioStatus(), PORTFOLIO_STATUS_MAX)
                || tooLong(data.portfolioIssue(), PORTFOLIO_ISSUE_MAX)) {
            throw new NonRetryableEventException("공고 서류 분석 회신의 필드 길이 초과");
        }
        if (data.outcome() == Outcome.SUCCEEDED) {
            if (data.error() != null) {
                throw new NonRetryableEventException("공고 서류 분석 성공 회신에 error가 있음");
            }
        } else {
            if (data.error() == null || !StringUtils.hasText(data.error().stage())
                    || !StringUtils.hasText(data.error().code())) {
                throw new NonRetryableEventException("공고 서류 분석 실패 정보 누락");
            }
            if (tooLong(data.error().stage(), ERROR_FIELD_MAX) || tooLong(data.error().code(), ERROR_FIELD_MAX)) {
                throw new NonRetryableEventException("공고 서류 분석 실패 정보 길이 초과");
            }
        }
        service.complete(envelope.correlationId(), data);
    }

    private static boolean isLong(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong();
    }

    private static boolean isInt(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToInt();
    }

    private static boolean isOneOf(JsonNode value, Set<String> allowed) {
        return value.isTextual() && allowed.contains(value.textValue());
    }

    private static boolean isNullOrOneOf(JsonNode value, Set<String> allowed) {
        return value.isMissingNode() || value.isNull() || isOneOf(value, allowed);
    }

    /** PostgreSQL varchar 길이는 문자(코드 포인트) 수로 센다. */
    private static boolean tooLong(String value, int max) {
        return value != null && value.codePointCount(0, value.length()) > max;
    }
}
