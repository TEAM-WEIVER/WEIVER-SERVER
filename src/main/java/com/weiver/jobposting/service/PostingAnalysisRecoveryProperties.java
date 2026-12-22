package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * 공고별 JD·서류 분석 응답 지연 감지 및 대조 복구 설정.
 *
 * <p>운영 타임아웃 수치와 AI 미수신(NOT_FOUND) 확정 정책은 AI 협의 전 미확정이므로 기본값으로 임의의 운영 수치를
 * 두지 않는다. 값이 설정되지 않으면 지연 기준은 비활성(null), NOT_FOUND 실패 확정 전환은 false다.
 */
@ConfigurationProperties(prefix = "weiver.posting-analysis.recovery")
public record PostingAnalysisRecoveryProperties(
        Duration jdDelayThreshold,
        Duration documentDelayThreshold,
        boolean treatNotFoundAsFailed
) {

    public static PostingAnalysisRecoveryProperties unconfigured() {
        return new PostingAnalysisRecoveryProperties(null, null, false);
    }

    public Optional<Duration> delayThreshold(Stage stage) {
        Objects.requireNonNull(stage, "stage must not be null");
        Duration threshold = switch (stage) {
            case JD -> jdDelayThreshold;
            case DOCUMENT -> documentDelayThreshold;
        };
        if (threshold == null) {
            return Optional.empty();
        }
        if (threshold.isZero() || threshold.isNegative()) {
            throw new IllegalArgumentException("단계별 지연 기준은 0보다 커야 합니다. stage=" + stage);
        }
        return Optional.of(threshold);
    }

    public Optional<OffsetDateTime> computeDeadline(Stage stage, OffsetDateTime requestedAt) {
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        return delayThreshold(stage).map(requestedAt::plus);
    }
}
