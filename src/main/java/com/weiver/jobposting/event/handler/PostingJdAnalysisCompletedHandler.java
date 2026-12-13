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
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class PostingJdAnalysisCompletedHandler implements DomainEventHandler {

    private final ObjectMapper mapper;
    private final PostingJdAnalysisService service;

    public PostingJdAnalysisCompletedHandler(ObjectMapper mapper, PostingJdAnalysisService service) {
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
        return EventType.POSTING_JD_ANALYSIS_COMPLETED;
    }

    @Override
    public void handle(EventEnvelope<JsonNode> envelope) {
        JsonNode payload = envelope.data();
        if (!StringUtils.hasText(envelope.correlationId()) || payload == null
                || !payload.path("applicant_id").isIntegralNumber()
                || !payload.path("applicant_id").canConvertToLong()
                || (payload.hasNonNull("jd_version") && (!payload.get("jd_version").isIntegralNumber()
                    || !payload.get("jd_version").canConvertToInt()))) {
            throw new NonRetryableEventException("공고 JD 요청 식별 정보 오류");
        }
        // enum 순번과 숫자 문자열을 정상 상태로 해석하지 않는다.
        if (!isOutcome(payload.path("outcome")) || (payload.hasNonNull("jd_status")
                && !isJdStatus(payload.get("jd_status")))) {
            throw new NonRetryableEventException("공고 JD 상태값 오류");
        }
        PostingJdAnalysisCompletedData data;
        try {
            data = mapper.convertValue(payload, PostingJdAnalysisCompletedData.class);
        } catch (IllegalArgumentException ex) {
            // 상위 리스너가 예외 전체를 기록하므로 원문이 포함될 수 있는 원인 예외를 전달하지 않는다.
            throw new NonRetryableEventException("공고 JD 회신 필드 형식 오류");
        }
        if (!StringUtils.hasText(data.postingPublicId())) {
            throw new NonRetryableEventException("공고 ID 또는 처리 결과 누락");
        }
        if (data.outcome() == PostingJdAnalysisCompletedData.Outcome.SUCCEEDED) {
            if (data.jdStatus() == null || data.error() != null
                    || (data.jdStatus() == JdStatus.OK && !data.hasResult())) {
                throw new NonRetryableEventException("공고 JD 성공 응답 오류");
            }
        } else if (data.error() == null || !StringUtils.hasText(data.error().stage())
                || !StringUtils.hasText(data.error().code())) {
            throw new NonRetryableEventException("공고 JD 실패 정보 누락");
        }
        service.complete(envelope.correlationId(), data);
    }

    private boolean isOutcome(JsonNode value) {
        return "SUCCEEDED".equals(value.textValue()) || "FAILED".equals(value.textValue());
    }

    private boolean isJdStatus(JsonNode value) {
        return "OK".equals(value.textValue()) || "INSUFFICIENT".equals(value.textValue());
    }
}
