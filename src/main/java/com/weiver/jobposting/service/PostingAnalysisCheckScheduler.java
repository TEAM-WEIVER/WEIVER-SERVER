package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventIds;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.repository.PostingAnalysisCheckRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;

/** 설정된 경우에만 지연 건의 상태를 조회한다. 원 분석의 재발행이나 시간 기반 실패 전환은 하지 않는다. */
@Slf4j
@Component
@EnableConfigurationProperties(PostingAnalysisCheckScheduler.Settings.class)
@ConditionalOnProperty("weiver.posting-analysis.recovery.check-interval")
public class PostingAnalysisCheckScheduler {

    @ConfigurationProperties("weiver.posting-analysis.recovery")
    record Settings(Duration checkInterval, Duration checkTtl) {
        Settings {
            if (checkInterval == null || checkInterval.toMillis() <= 0
                    || checkTtl == null || checkTtl.toMillis() <= 0) {
                throw new IllegalArgumentException("상태 조회 주기와 ID 보관 시간은 각각 1ms 이상이어야 합니다.");
            }
        }
    }

    private final PostingAnalysisAttemptService attempts;
    private final PostingAnalysisReconciliationService reconciliation;
    private final PostingAnalysisCheckRepository checks;
    private final DomainEventPublisher publisher;
    private final Duration checkTtl;

    public PostingAnalysisCheckScheduler(PostingAnalysisAttemptService attempts,
                                         PostingAnalysisReconciliationService reconciliation,
                                         PostingAnalysisCheckRepository checks,
                                         DomainEventPublisher publisher,
                                         Settings settings) {
        this.attempts = attempts;
        this.reconciliation = reconciliation;
        this.checks = checks;
        this.publisher = publisher;
        this.checkTtl = settings.checkTtl();
    }

    @Scheduled(fixedDelayString = "${weiver.posting-analysis.recovery.check-interval}")
    public void scan() {
        OffsetDateTime now = OffsetDateTime.now();
        for (Stage stage : Stage.values()) {
            try {
                scan(stage, now);
            } catch (RuntimeException ex) {
                log.error("분석 지연 목록 조회 실패. stage={}, exception={}", stage, ex.getClass().getName());
            }
        }
    }

    void scan(Stage stage, OffsetDateTime now) {
        for (var attempt : attempts.findDelayedAttempts(stage, now)) {
            try {
                String checkId = EventIds.newEventId();
                if (!checks.reserve(stage.name(), attempt.eventId(), checkId, checkTtl)) {
                    continue;
                }
                var request = reconciliation.prepareAsyncCheck(attempt.eventId(), now).orElse(null);
                if (request != null) {
                    publisher.publish(EventEnvelope.request(
                            EventType.POSTING_ANALYSIS_STATUS_CHECK_REQUESTED, request, checkId));
                }
            } catch (RuntimeException ex) {
                // 대조 발행 실패도 원 분석 실패가 아니다. 조회 ID 만료 뒤 다음 스캔에서 다시 확인한다.
                log.warn("분석 상태 조회 발행 실패. stage={}, eventId={}, exception={}",
                        stage, attempt.eventId(), ex.getClass().getName());
            }
        }
    }
}
