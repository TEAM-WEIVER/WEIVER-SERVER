package com.weiver.interview.service;

import com.weiver.global.metrics.type.AiFlow;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.service.InterviewFlowService.RecoveryResult;
import com.weiver.interview.type.InterviewSessionStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * AI 회신이 없는 면접을 주기적으로 찾아 다시 요청하거나 실패로 끝낸다(#280).
 * {@code weiver.interview.recovery.check-interval}이 없으면 빈을 만들지 않는다. 운영값을 정하지 않아 기본값도 두지 않는다.
 */
@Slf4j
@Component
@EnableConfigurationProperties(InterviewRecoveryScheduler.Settings.class)
@ConditionalOnProperty("weiver.interview.recovery.check-interval")
public class InterviewRecoveryScheduler {

    private static final String RECOVERY = "weiver.interview.recovery";
    /** 상태와 요청 횟수마다 한 번에 처리할 최대 건수. */
    private static final Limit BATCH = Limit.of(50);

    /** 각 목록의 n번째 값은 n번째 요청 뒤 기다릴 시간이다. 목록 길이가 최초 요청을 포함한 최대 요청 횟수다. */
    @ConfigurationProperties("weiver.interview.recovery")
    record Settings(Duration checkInterval, List<Duration> questionWaits,
                    List<Duration> transcriptSaveWaits, List<Duration> reportWaits) {
        Settings {
            if (!isPositive(checkInterval) || !isValid(questionWaits)
                    || !isValid(transcriptSaveWaits) || !isValid(reportWaits)) {
                throw new IllegalArgumentException("면접 복구의 확인 주기와 단계별 대기 시간은 모두 있어야 하고 각각 1ms 이상이어야 합니다.");
            }
        }

        private static boolean isValid(List<Duration> waits) {
            return waits != null && !waits.isEmpty() && waits.stream().allMatch(Settings::isPositive);
        }

        private static boolean isPositive(Duration duration) {
            return duration != null && duration.toMillis() > 0;
        }
    }

    private final InterviewFlowService interviewFlowService;
    private final InterviewSessionRepository interviewSessionRepository;
    private final MeterRegistry meterRegistry;
    private final Settings settings;

    public InterviewRecoveryScheduler(InterviewFlowService interviewFlowService,
                                      InterviewSessionRepository interviewSessionRepository,
                                      MeterRegistry meterRegistry,
                                      Settings settings) {
        this.interviewFlowService = interviewFlowService;
        this.interviewSessionRepository = interviewSessionRepository;
        this.meterRegistry = meterRegistry;
        this.settings = settings;
        // 처음 생긴 시계열의 값은 Prometheus increase()에 잡히지 않으므로 0으로 미리 등록한다.
        for (AiFlow flow : List.of(AiFlow.INTERVIEW_QUESTION, AiFlow.INTERVIEW_TRANSCRIPT_SAVE, AiFlow.INTERVIEW_REPORT)) {
            counter(flow, RecoveryResult.RETRIED);
            counter(flow, RecoveryResult.FAILED);
        }
    }

    @Scheduled(fixedDelayString = "${weiver.interview.recovery.check-interval}")
    public void scan() {
        try {
            scan(InterviewSessionStatus.WAITING_FOR_QUESTION, AiFlow.INTERVIEW_QUESTION, settings.questionWaits());
            scan(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED, AiFlow.INTERVIEW_TRANSCRIPT_SAVE,
                    settings.transcriptSaveWaits());
            scan(InterviewSessionStatus.REPORT_REQUESTED, AiFlow.INTERVIEW_REPORT, settings.reportWaits());
        } catch (AmqpException ex) {
            // 브로커가 꺼진 동안 다른 세션의 요청 횟수까지 쓰지 않게 이번 확인을 멈춘다.
            log.warn("[Interview] 재요청을 발행하지 못해 이번 확인을 멈춥니다. exception={}", ex.getClass().getName());
        }
    }

    /** 요청 횟수마다 따로 찾는다. 함께 찾으면 더 오래 기다려야 하는 세션이 {@link #BATCH}를 채워 다른 세션이 밀린다. */
    private void scan(InterviewSessionStatus status, AiFlow flow, List<Duration> waits) {
        for (int attempts = 1; attempts <= waits.size(); attempts++) {
            LocalDateTime cutoff = LocalDateTime.now().minus(waits.get(attempts - 1));
            for (UUID sessionId : interviewSessionRepository.findStalledSessionIds(
                    status, attempts, waits.size(), cutoff, BATCH)) {
                recover(sessionId, status, flow, waits);
            }
        }
    }

    private void recover(UUID sessionId, InterviewSessionStatus status, AiFlow flow, List<Duration> waits) {
        try {
            RecoveryResult result = interviewFlowService.recoverStalled(sessionId, status, waits, LocalDateTime.now());
            if (result != RecoveryResult.SKIPPED) {
                counter(flow, result).increment();
            }
        } catch (AmqpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.error("[Interview] 면접 복구 실패. sessionId={}, status={}, exception={}",
                    sessionId, status, ex.getClass().getName());
        }
    }

    private Counter counter(AiFlow flow, RecoveryResult result) {
        return meterRegistry.counter(RECOVERY, "flow", flow.getTag(), "result", result.name().toLowerCase(Locale.ROOT));
    }
}
