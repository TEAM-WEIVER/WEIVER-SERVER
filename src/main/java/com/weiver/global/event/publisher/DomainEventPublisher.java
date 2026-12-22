package com.weiver.global.event.publisher;

import com.weiver.global.event.config.RabbitMqProperties;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.util.EventHeaders;
import com.weiver.global.event.util.EventRoutingKeys;
import com.weiver.global.logging.util.TraceIdGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@Slf4j
@Component
@RequiredArgsConstructor
public class DomainEventPublisher {

    private static final long PUBLISH_CONFIRM_TIMEOUT_SECONDS = 10L;
    private static final String TRACE_ID = "traceId";

    private final RabbitTemplate rabbitTemplate;
    private final RabbitMqProperties properties;

    /** 브로커 미전달이 확정된 발행 실패 정보(동기 전송 예외, 라우팅 반환 또는 명시적 NACK). confirm timeout은 미확정이므로 제외한다. */
    public record PublishFailure(String eventId, String errorCode, String reason) {
    }

    public void publish(EventEnvelope<?> envelope) {
        publish(envelope, null);
    }

    /**
     * 이벤트를 발행하고, 브로커 미전달이 확정된 경우(동기 전송 예외, 라우팅 반환 또는 명시적 NACK)에만 콜백을 알린다.
     * publisher confirm timeout이나 채널 예외는 브로커 도착 여부가 불명확하므로 실패 확정 콜백을 호출하지 않는다.
     */
    public void publish(EventEnvelope<?> envelope, Consumer<PublishFailure> onConfirmedFailure) {
        validateEnvelope(envelope);

        String routingKey = EventRoutingKeys.from(envelope.eventType());
        // confirm 콜백은 다른 스레드에서 돌아 MDC가 없으므로, 발행 스레드에서 읽은 값을 콜백 로그에 직접 넘긴다.
        String traceId = resolveTraceId();
        CorrelationData correlationData = new CorrelationData(envelope.eventId());

        try {
            rabbitTemplate.convertAndSend(
                    properties.domainExchange(),
                    routingKey,
                    envelope,
                    message -> {
                        message.getMessageProperties().setHeader(EventHeaders.TRACE_ID, traceId);
                        return message;
                    },
                    correlationData
            );
        } catch (RuntimeException ex) {
            notifyConfirmedFailure(onConfirmedFailure, new PublishFailure(
                    envelope.eventId(), "BROKER_SEND_FAILED", ex.getClass().getSimpleName()));
            throw ex;
        }

        correlationData.getFuture().orTimeout(PUBLISH_CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS).whenComplete((confirm, ex) -> {
            // mandatory 반환은 ACK보다 먼저 기록된다. ACK는 큐까지 전달됐음을 보장하지 않는다.
            var returned = correlationData.getReturned();
            if (returned != null) {
                log.error("RabbitMQ routing failed. traceId={}, eventId={}, routingKey={}, replyCode={}",
                        traceId, envelope.eventId(), routingKey, returned.getReplyCode());
                notifyConfirmedFailure(onConfirmedFailure, new PublishFailure(
                        envelope.eventId(), "BROKER_RETURNED", returned.getReplyText()));
                return;
            }
            if (ex != null) {
                log.error("RabbitMQ publish confirm failed. traceId={}, eventId={}, eventType={}, routingKey={}",
                        traceId,
                        envelope.eventId(),
                        envelope.eventType(),
                        routingKey,
                        ex
                );
                return;
            }
            if (confirm == null || !confirm.isAck()) {
                String reason = confirm != null ? confirm.getReason() : null;
                log.error(
                        "RabbitMQ publish not acknowledged. traceId={}, eventId={}, eventType={}, routingKey={}, reason={}",
                        traceId,
                        envelope.eventId(),
                        envelope.eventType(),
                        routingKey,
                        reason
                );
                // Spring Rabbit은 채널 종료 시 미확인 건에 cause를 붙여 NACK을 합성한다.
                // 브로커의 basic.nack에는 reason이 없다. 전송 여부가 불명확하면 대조 대상으로 남긴다.
                if (confirm != null && reason == null) {
                    notifyConfirmedFailure(onConfirmedFailure, new PublishFailure(
                            envelope.eventId(), "BROKER_NACKED", null));
                }
                return;
            }

            log.info(
                    "RabbitMQ event published. traceId={}, eventId={}, eventType={}, correlationId={}, routingKey={}",
                    traceId,
                    envelope.eventId(),
                    envelope.eventType(),
                    envelope.correlationId(),
                    routingKey
            );
        });
    }

    private void notifyConfirmedFailure(Consumer<PublishFailure> onConfirmedFailure, PublishFailure failure) {
        if (onConfirmedFailure == null) {
            return;
        }
        try {
            onConfirmedFailure.accept(failure);
        } catch (RuntimeException callbackEx) {
            log.error("RabbitMQ publish failure callback failed. eventId={}, errorCode={}",
                    failure.eventId(), failure.errorCode(), callbackEx);
        }
    }

    /**
     * DB 변경이 커밋된 뒤 이벤트를 발행해 DB 상태와 메시지 순서를 맞춘다.
     * 활성 트랜잭션 동기화가 없으면 즉시 발행한다.
     */
    public void publishAfterCommit(EventEnvelope<?> envelope) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            publish(envelope);
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publish(envelope);
            }
        });
    }

    /**
     * HTTP 요청·리스너 스레드는 MDC traceId를 그대로 쓰고,
     * MDC가 없는 스레드(스케줄러, 전용 스레드풀)는 새로 만든다.
     */
    private String resolveTraceId() {
        String traceId = MDC.get(TRACE_ID);
        if (StringUtils.hasText(traceId)) {
            return traceId;
        }
        return TraceIdGenerator.generate();
    }

    private void validateEnvelope(EventEnvelope<?> envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("Event envelope must not be null");
        }
        if (!StringUtils.hasText(envelope.eventId())) {
            throw new IllegalArgumentException("event_id is required for publishing");
        }
        if (envelope.eventType() == null) {
            throw new IllegalArgumentException("event_type is required for publishing");
        }
    }
}
