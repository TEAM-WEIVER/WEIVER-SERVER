package com.weiver.global.event.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import com.weiver.global.event.consumer.DomainEventDispatcher;
import com.weiver.global.event.consumer.DomainEventHandler;
import com.weiver.global.event.consumer.DomainEventListener;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.util.EventRoutingKeys;
import com.weiver.global.event.validation.EventEnvelopeValidator;
import com.weiver.jobposting.event.dto.JdAnalysisCompletedData;
import com.weiver.matching.event.dto.MatchingCompletedData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Testcontainers
class RabbitTopologyConfigTest {

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.6-management");

    private final RabbitMqProperties properties = new RabbitMqProperties(
            "domain.events", "domain.events.dlx", "spring.domain.events.queue",
            "spring.domain.events.dlq", "ai.domain.events.queue", "ai.domain.events.dlq");

    private Connection connection;
    private Channel channel;

    @BeforeEach
    void setUp() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setUri(RABBIT.getAmqpUrl());
        connection = factory.newConnection();
        channel = connection.createChannel();

        // 실제 설정의 모든 빈을 선언해 새 바인딩도 빠짐없이 검증한다.
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(RabbitMqProperties.class, () -> properties);
            context.register(RabbitTopologyConfig.class);
            context.refresh();
            for (TopicExchange exchange : context.getBeansOfType(TopicExchange.class).values()) {
                channel.exchangeDeclare(exchange.getName(), exchange.getType(), exchange.isDurable());
            }
            for (Queue queue : context.getBeansOfType(Queue.class).values()) {
                channel.queueDeclare(queue.getName(), queue.isDurable(), queue.isExclusive(),
                        queue.isAutoDelete(), queue.getArguments());
                channel.queuePurge(queue.getName());
            }
            for (Binding binding : context.getBeansOfType(Binding.class).values()) {
                channel.queueBind(binding.getDestination(), binding.getExchange(),
                        binding.getRoutingKey(), binding.getArguments());
            }
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (channel != null) {
            channel.close();
        }
        if (connection != null) {
            connection.close();
        }
    }

    @DisplayName("처리 실패 메시지는 실패한 큐의 DLQ에만 한 건 쌓인다")
    @ParameterizedTest(name = "{0} → {1} DLQ")
    @CsvSource({
            "jd.analysis.completed, spring",
            "interview.question.generated, spring",
            "interview.transcript.saved, spring",
            "jd.analysis.requested, ai"
    })
    void rejectedMessageGoesOnlyToItsOwnDlq(String routingKey, String side) throws Exception {
        // given
        boolean spring = side.equals("spring");
        String sourceQueue = spring ? properties.springQueue() : properties.aiQueue();
        String targetDlq = spring ? properties.springDlq() : properties.aiDlq();
        String otherDlq = spring ? properties.aiDlq() : properties.springDlq();
        byte[] body = (side + "-side-failure:" + routingKey).getBytes(StandardCharsets.UTF_8);
        channel.basicPublish(properties.domainExchange(), routingKey, null, body);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(channel.messageCount(sourceQueue)).isEqualTo(1));

        // when: 리스너와 같은 basicNack(requeue=false) 경로로 실패시킨다.
        GetResponse received = channel.basicGet(sourceQueue, false);
        assertThat(received).isNotNull();
        channel.basicNack(received.getEnvelope().getDeliveryTag(), false, false);

        // then: 양쪽 DLQ 개수와 실제 본문을 함께 확인한다.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(channel.messageCount(targetDlq)).as(targetDlq).isEqualTo(1);
            assertThat(channel.messageCount(otherDlq)).as(otherDlq).isZero();
        });
        GetResponse deadLetter = channel.basicGet(targetDlq, true);
        assertThat(deadLetter).isNotNull();
        assertThat(deadLetter.getBody()).isEqualTo(body);
        assertThat(deadLetter.getEnvelope().getRoutingKey()).isEqualTo(routingKey);
        assertThat(channel.messageCount(targetDlq)).isZero();
        assertThat(channel.messageCount(otherDlq)).isZero();
    }

    @DisplayName("기업 결과 핸들러가 없는 버전은 늦은 회신을 공유 Spring DLQ로 보낸다")
    @ParameterizedTest
    @EnumSource(value = EventType.class, names = {"JD_ANALYSIS_COMPLETED", "MATCHING_COMPLETED"})
    void missingCompanyHandlerDeadLettersLateReply(EventType type) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var listener = new DomainEventListener(mapper, new EventEnvelopeValidator(),
                new DomainEventDispatcher(List.of()));
        String routingKey = EventRoutingKeys.from(type);
        Object data = switch (type) {
            case JD_ANALYSIS_COMPLETED -> new JdAnalysisCompletedData(10L, 20L, "공고 내용", List.of(0.5));
            case MATCHING_COMPLETED -> new MatchingCompletedData(10L, List.of());
            default -> throw new IllegalArgumentException("기업 결과 이벤트가 필요합니다.");
        };
        byte[] body = mapper.writeValueAsBytes(EventEnvelope.result(type, data,
                UUID.randomUUID().toString(), UUID.randomUUID().toString()));

        deliverToListener(listener, routingKey, body);

        assertOnlySpringDlqHas(routingKey, body);
    }

    @DisplayName("미지원 이벤트 종류와 버전은 Spring DLQ로 보내고, 그 값만 정상이면 처리한다")
    @ParameterizedTest(name = "{0}={1}")
    @CsvSource({
            "event_type, UNKNOWN_EVENT, INTERVIEW_QUESTION_GENERATED",
            "version, 2.0, 1.0"
    })
    void unsupportedEnvelopeValueDeadLetters(String field, String unsupported, String supported) throws Exception {
        // given
        var mapper = new ObjectMapper().findAndRegisterModules();
        DomainEventHandler handler = mock(DomainEventHandler.class);
        when(handler.support()).thenReturn(EventType.INTERVIEW_QUESTION_GENERATED);
        var listener = new DomainEventListener(mapper, new EventEnvelopeValidator(),
                new DomainEventDispatcher(List.of(handler)));
        String routingKey = EventRoutingKeys.from(EventType.INTERVIEW_QUESTION_GENERATED);
        ObjectNode envelope = mapper.valueToTree(EventEnvelope.result(EventType.INTERVIEW_QUESTION_GENERATED,
                mapper.createObjectNode(), UUID.randomUUID().toString(), UUID.randomUUID().toString()));
        byte[] supportedBody = mapper.writeValueAsBytes(envelope.put(field, supported));
        byte[] unsupportedBody = mapper.writeValueAsBytes(envelope.put(field, unsupported));

        // 대조: 정상값이면 핸들러까지 간다.
        deliverToListener(listener, routingKey, supportedBody);
        verify(handler).handle(any());
        clearInvocations(handler);

        // when
        deliverToListener(listener, routingKey, unsupportedBody);

        // then: 대조 메시지가 DLQ로 갔다면 첫 본문과 개수가 어긋난다.
        verify(handler, never()).handle(any());
        assertOnlySpringDlqHas(routingKey, unsupportedBody);
    }

    private void deliverToListener(DomainEventListener listener, String routingKey, byte[] body) throws Exception {
        channel.basicPublish(properties.domainExchange(), routingKey, null, body);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(channel.messageCount(properties.springQueue())).isEqualTo(1));

        GetResponse received = channel.basicGet(properties.springQueue(), false);
        var headers = new MessageProperties();
        headers.setDeliveryTag(received.getEnvelope().getDeliveryTag());
        listener.onMessage(new Message(received.getBody(), headers), channel);
    }

    private void assertOnlySpringDlqHas(String routingKey, byte[] body) throws Exception {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(channel.messageCount(properties.springDlq())).isEqualTo(1));
        GetResponse deadLetter = channel.basicGet(properties.springDlq(), true);
        assertThat(deadLetter.getBody()).isEqualTo(body);
        assertThat(deadLetter.getEnvelope().getRoutingKey()).isEqualTo(routingKey);
        assertThat(channel.messageCount(properties.springDlq())).isZero();
        assertThat(channel.messageCount(properties.aiDlq())).isZero();
    }
}
