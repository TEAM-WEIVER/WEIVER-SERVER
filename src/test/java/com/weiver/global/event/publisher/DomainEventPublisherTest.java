package com.weiver.global.event.publisher;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.weiver.global.event.config.RabbitMqProperties;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;

@ExtendWith(MockitoExtension.class)
class DomainEventPublisherTest {

    private static final String TRACE_ID_HEADER = "trace_id";

    private final RabbitMqProperties properties = new RabbitMqProperties(
            "domain.events", "domain.events.dlx",
            "spring.domain.events.queue", "spring.domain.events.dlq",
            "ai.domain.events.queue", "ai.domain.events.dlq"
    );

    @Mock
    private RabbitTemplate rabbitTemplate;

    @Captor
    private ArgumentCaptor<MessagePostProcessor> postProcessorCaptor;

    @Captor
    private ArgumentCaptor<CorrelationData> correlationDataCaptor;

    private DomainEventPublisher publisher;
    private Logger publisherLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        publisher = new DomainEventPublisher(rabbitTemplate, properties);
        publisherLogger = (Logger) LoggerFactory.getLogger(DomainEventPublisher.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        publisherLogger.addAppender(logAppender);
        MDC.clear();
    }

    @AfterEach
    void tearDown() {
        publisherLogger.detachAppender(logAppender);
        MDC.clear();
    }

    @Test
    @DisplayName("MDC에 traceId가 있으면 그 값을 trace_id 메시지 헤더에 싣는다")
    void publish_WithMdcTraceId_PutsItInHeader() throws Exception {
        // given
        MDC.put("traceId", "http-123");

        // when
        publisher.publish(requestEnvelope());

        // then
        assertThat(publishedTraceIdHeader()).isEqualTo("http-123");
    }

    @Test
    @DisplayName("MDC에 traceId가 없으면 새 traceId를 만들어 trace_id 메시지 헤더에 싣는다")
    void publish_WithoutMdcTraceId_GeneratesNewOne() throws Exception {
        // given
        // MDC 비어 있음 (스케줄러·전용 스레드풀 스레드)

        // when
        publisher.publish(requestEnvelope());

        // then
        assertThat(publishedTraceIdHeader()).isNotBlank();
    }

    @Test
    @DisplayName("발행 성공 로그는 콜백 스레드에 MDC가 없어도 헤더와 같은 traceId를 남긴다")
    void publish_SuccessLog_UsesSameTraceIdWithoutCallbackMdc() throws Exception {
        // given
        MDC.put("traceId", "http-123");
        publisher.publish(requestEnvelope());
        String headerTraceId = publishedTraceIdHeader();

        // when
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(true, null), null);

        // then
        ILoggingEvent event = singleLog("RabbitMQ event published");
        assertThat(event.getFormattedMessage()).contains("traceId=" + headerTraceId);
        assertThat(event.getMDCPropertyMap()).doesNotContainKey("traceId");
    }

    @Test
    @DisplayName("MDC가 없는 스레드에서 발행해도 발행 성공 로그에 헤더에 실은 새 traceId를 남긴다")
    void publish_SuccessLog_WithGeneratedTraceId() throws Exception {
        // given
        publisher.publish(requestEnvelope());
        String headerTraceId = publishedTraceIdHeader();

        // when
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(true, null), null);

        // then
        assertThat(singleLog("RabbitMQ event published").getFormattedMessage())
                .contains("traceId=" + headerTraceId);
    }

    @Test
    @DisplayName("브로커가 nack하면 발행 실패 로그에 같은 traceId를 남긴다")
    void publish_NackLog_UsesSameTraceId() throws Exception {
        // given
        MDC.put("traceId", "http-123");
        publisher.publish(requestEnvelope());

        // when
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(false, "nack-reason"), null);

        // then
        assertThat(singleLog("RabbitMQ publish not acknowledged").getFormattedMessage())
                .contains("traceId=http-123");
    }

    @Test
    @DisplayName("publisher confirm이 실패하면 confirm 실패 로그에 같은 traceId를 남긴다")
    void publish_ConfirmFailureLog_UsesSameTraceId() throws Exception {
        // given
        MDC.put("traceId", "http-123");
        publisher.publish(requestEnvelope());

        // when
        completeOnOtherThread(capturedFuture(), null, new IllegalStateException("channel closed"));

        // then
        assertThat(singleLog("RabbitMQ publish confirm failed").getFormattedMessage())
                .contains("traceId=http-123");
    }

    @Test
    @DisplayName("동기 전송 예외가 나면 BROKER_SEND_FAILED 콜백을 알리고 예외를 다시 던진다")
    void publish_SyncSendFailure_NotifiesConfirmedFailureAndRethrows() {
        // given
        willThrow(new IllegalStateException("broker down")).given(rabbitTemplate)
                .convertAndSend(any(String.class), any(String.class), any(Object.class),
                        any(MessagePostProcessor.class), any(CorrelationData.class));
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();

        // when / then
        assertThatThrownBy(() -> publisher.publish(requestEnvelope(), failures::add))
                .isInstanceOf(IllegalStateException.class);
        assertThat(failures).containsExactly(
                new DomainEventPublisher.PublishFailure("event-1", "BROKER_SEND_FAILED", "IllegalStateException"));
    }

    @Test
    @DisplayName("브로커가 NACK하면 BROKER_NACKED 콜백을 호출한다")
    void publish_Nack_NotifiesConfirmedFailure() throws Exception {
        // given
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();
        publisher.publish(requestEnvelope(), failures::add);

        // when
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(false, null), null);

        // then
        assertThat(failures).containsExactly(
                new DomainEventPublisher.PublishFailure("event-1", "BROKER_NACKED", null));
    }

    @Test
    @DisplayName("publisher confirm 타임아웃이나 채널 예외는 전달 여부가 불명확하므로 실패 확정 콜백을 호출하지 않는다")
    void publish_ConfirmTimeoutOrException_DoesNotNotifyConfirmedFailure() throws Exception {
        // given
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();
        publisher.publish(requestEnvelope(), failures::add);

        // when
        completeOnOtherThread(capturedFuture(), null, new TimeoutException("confirm timed out"));

        // then
        assertThat(failures).isEmpty();
    }

    @Test
    @DisplayName("브로커가 ACK하면 실패 확정 콜백을 호출하지 않는다")
    void publish_Ack_DoesNotNotifyConfirmedFailure() throws Exception {
        // given
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();
        publisher.publish(requestEnvelope(), failures::add);

        // when
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(true, null), null);

        // then
        assertThat(failures).isEmpty();
    }

    private EventEnvelope<Map<String, Object>> requestEnvelope() {
        return EventEnvelope.request(
                EventType.APPLICANT_ANALYSIS_REQUESTED,
                Map.of("applicant_id", 1L),
                "event-1"
        );
    }

    private String publishedTraceIdHeader() throws Exception {
        then(rabbitTemplate).should().convertAndSend(
                eq("domain.events"),
                eq("applicant.analysis.requested"),
                any(Object.class),
                postProcessorCaptor.capture(),
                correlationDataCaptor.capture()
        );
        Message message = postProcessorCaptor.getValue()
                .postProcessMessage(new Message(new byte[0], new MessageProperties()));
        return message.getMessageProperties().getHeader(TRACE_ID_HEADER);
    }

    private CompletableFuture<CorrelationData.Confirm> capturedFuture() {
        then(rabbitTemplate).should().convertAndSend(
                any(String.class),
                any(String.class),
                any(Object.class),
                any(MessagePostProcessor.class),
                correlationDataCaptor.capture()
        );
        return correlationDataCaptor.getValue().getFuture();
    }

    private void completeOnOtherThread(
            CompletableFuture<CorrelationData.Confirm> future,
            CorrelationData.Confirm confirm,
            Throwable failure
    ) throws InterruptedException {
        Thread callbackThread = new Thread(() -> {
            MDC.clear();
            if (failure != null) {
                future.completeExceptionally(failure);
            } else {
                future.complete(confirm);
            }
        });
        callbackThread.start();
        callbackThread.join();
    }

    private ILoggingEvent singleLog(String messagePrefix) {
        return logAppender.list.stream()
                .filter(event -> event.getFormattedMessage().startsWith(messagePrefix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("log not found: " + messagePrefix));
    }

    @Test
    void returnedMessageFailsEvenWhenAcked() throws Exception {
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();
        publisher.publish(requestEnvelope(), failures::add);
        var future = capturedFuture();
        correlationDataCaptor.getValue().setReturned(new org.springframework.amqp.core.ReturnedMessage(
                new Message(new byte[0]), 312, "NO_ROUTE", "domain.events", "missing"));
        completeOnOtherThread(future, new CorrelationData.Confirm(true, null), null);
        assertThat(failures).extracting(DomainEventPublisher.PublishFailure::errorCode)
                .containsExactly("BROKER_RETURNED");
    }

    @Test
    void channelShutdownDoesNotConfirmFailure() throws Exception {
        List<DomainEventPublisher.PublishFailure> failures = new ArrayList<>();
        publisher.publish(requestEnvelope(), failures::add);
        completeOnOtherThread(capturedFuture(), new CorrelationData.Confirm(false, "channel shutdown"), null);
        assertThat(failures).isEmpty();
    }
}
