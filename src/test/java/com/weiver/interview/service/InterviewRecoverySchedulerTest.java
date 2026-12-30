package com.weiver.interview.service;

import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.service.InterviewFlowService.RecoveryResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.weiver.interview.type.InterviewSessionStatus.REPORT_REQUESTED;
import static com.weiver.interview.type.InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED;
import static com.weiver.interview.type.InterviewSessionStatus.WAITING_FOR_QUESTION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class InterviewRecoverySchedulerTest {

    @EnableScheduling
    @Import(InterviewRecoveryScheduler.class)
    static class TestScheduling {}

    private static final String PREFIX = "weiver.interview.recovery.";
    private static final List<Duration> QUESTION_WAITS =
            List.of(Duration.ofMinutes(3), Duration.ofMinutes(6), Duration.ofMinutes(12));
    private static final List<Duration> TRANSCRIPT_SAVE_WAITS = List.of(Duration.ofMinutes(20), Duration.ofMinutes(40));
    private static final List<Duration> REPORT_WAITS = List.of(Duration.ofMinutes(30));

    private final InterviewFlowService flow = mock(InterviewFlowService.class);
    private final InterviewSessionRepository sessions = mock(InterviewSessionRepository.class);
    private final MeterRegistry meters = new SimpleMeterRegistry();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final UUID report = UUID.randomUUID();

    private final ApplicationContextRunner unconfigured = new ApplicationContextRunner()
            .withUserConfiguration(TestScheduling.class)
            .withBean(InterviewFlowService.class, () -> flow)
            .withBean(InterviewSessionRepository.class, () -> sessions)
            .withBean(MeterRegistry.class, () -> meters);
    private final ApplicationContextRunner configured = unconfigured.withPropertyValues(
            PREFIX + "check-interval=1h", PREFIX + "question-waits=3m,6m,12m",
            PREFIX + "transcript-save-waits=20m,40m", PREFIX + "report-waits=30m");

    @BeforeEach
    void setUp() {
        given(sessions.findStalledSessionIds(eq(WAITING_FOR_QUESTION), eq(1), eq(3), any(), any()))
                .willReturn(List.of(first, second));
        given(sessions.findStalledSessionIds(eq(REPORT_REQUESTED), eq(1), eq(1), any(), any()))
                .willReturn(List.of(report));
        given(flow.recoverStalled(any(), any(), any(), any())).willReturn(RecoveryResult.SKIPPED);
    }

    @Test
    @DisplayName("확인 주기 설정이 없으면 빈을 만들지 않고 아무것도 하지 않는다")
    void noIntervalDisablesScheduling() {
        unconfigured.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(InterviewRecoveryScheduler.class);
            verifyNoInteractions(flow, sessions);
            assertThat(meters.getMeters()).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"question-waits=", "transcript-save-waits=", "report-waits=", "question-waits=3m,0s",
            "report-waits=-1m", "check-interval=0s", "check-interval="})
    @DisplayName("켰는데 확인 주기나 대기 시간이 비었거나 0 이하면 서버가 뜨지 않는다")
    void invalidSettingsFailStartup(String property) {
        configured.withPropertyValues(PREFIX + property).run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("켰는데 대기 시간 설정이 없으면 서버가 뜨지 않는다")
    void missingWaitsFailStartup() {
        unconfigured.withPropertyValues(PREFIX + "check-interval=1h").run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("단계마다 설정한 대기 시간 목록으로 확인하고, 한 건이 실패해도 계속하며 결과를 센다")
    void scan_ContinuesAfterSingleFailureAndCountsResults() {
        given(flow.recoverStalled(eq(first), any(), any(), any())).willThrow(new IllegalStateException());
        given(flow.recoverStalled(eq(second), any(), any(), any())).willReturn(RecoveryResult.RETRIED);
        given(flow.recoverStalled(eq(report), any(), any(), any())).willReturn(RecoveryResult.FAILED);

        configured.run(context -> {
            verify(flow, timeout(3000)).recoverStalled(eq(report), eq(REPORT_REQUESTED), eq(REPORT_WAITS), any());
            verify(flow).recoverStalled(eq(second), eq(WAITING_FOR_QUESTION), eq(QUESTION_WAITS), any());
            for (int attempts = 1; attempts <= TRANSCRIPT_SAVE_WAITS.size(); attempts++) {
                verify(sessions).findStalledSessionIds(eq(TRANSCRIPT_SAVE_REQUESTED), eq(attempts), eq(2), any(), any());
            }
        });

        // 컨텍스트가 닫히면 첫 확인이 끝난 것이다. 결과가 없는 조합도 0으로 등록돼 있다.
        assertThat(meters.find("weiver.interview.recovery").counters()).hasSize(6);
        assertThat(count("interview_question", "retried")).isEqualTo(1);
        assertThat(count("interview_question", "failed")).isZero();
        assertThat(count("interview_transcript_save", "failed")).isZero();
        assertThat(count("interview_report", "failed")).isEqualTo(1);
    }

    @Test
    @DisplayName("브로커에 발행하지 못하면 이번 확인을 멈춰 다른 세션의 요청 횟수를 쓰지 않는다")
    void scan_StopsWhenBrokerIsUnavailable() {
        given(flow.recoverStalled(eq(first), any(), any(), any()))
                .willThrow(new AmqpConnectException(new java.net.ConnectException()));
        InterviewRecoveryScheduler scheduler = new InterviewRecoveryScheduler(flow, sessions, meters,
                new InterviewRecoveryScheduler.Settings(
                        Duration.ofHours(1), QUESTION_WAITS, TRANSCRIPT_SAVE_WAITS, REPORT_WAITS));

        scheduler.scan();

        verify(flow).recoverStalled(eq(first), any(), any(), any());
        verify(flow, never()).recoverStalled(eq(second), any(), any(), any());
        verify(sessions, never()).findStalledSessionIds(eq(REPORT_REQUESTED), anyInt(), anyInt(), any(), any());
    }

    private double count(String flowTag, String result) {
        return meters.get("weiver.interview.recovery").tags("flow", flowTag, "result", result).counter().count();
    }
}
