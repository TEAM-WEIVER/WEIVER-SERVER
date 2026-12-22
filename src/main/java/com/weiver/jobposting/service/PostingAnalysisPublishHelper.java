package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.publisher.DomainEventPublisher;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 공고별 분석 요청 이벤트를 커밋 후에 발행하고, 브로커 미전달이 확정된 경우(동기 전송 실패·라우팅 반환·명시적 NACK)
 * 해당 시도만 실패(EVENT_PUBLISH)로 보상 전환한다.
 *
 * <p>#265 분석하기 버튼 발행부에서 사용한다. 트랜잭션이 롤백되면 afterCommit이 실행되지 않아 발행 0건이다.
 * publisher confirm timeout은 전달 여부가 불명확하므로 실패 확정하지 않고 응답 지연 대조 대상에 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostingAnalysisPublishHelper {

    private final DomainEventPublisher publisher;
    private final PostingAnalysisAttemptService attemptService;

    private final ExecutorService failureExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @PreDestroy
    void close() {
        failureExecutor.close();
    }

    /** 활성 트랜잭션 커밋 후에 발행하고, 동기 실패·라우팅 반환·명시적 NACK 시 해당 시도를 실패 확정한다. */
    public void publishAfterCommit(EventEnvelope<?> envelope) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            publishNow(envelope);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publishNow(envelope);
            }
        });
    }

    /** 즉시 발행을 시도한다. 동기 전송 오류가 나면 실패 확정 보상 후 false를 돌려준다. */
    public boolean publishNow(EventEnvelope<?> envelope) {
        try {
            // afterCommit은 아직 원래 커넥션을 점유한다. 실패 기록을 기다리지 않고 반환해야 풀이 고갈되지 않는다.
            publisher.publish(envelope, failure -> {
                Runnable recordFailure = () -> {
                    try {
                        attemptService.markPublishFailed(failure.eventId(), failure.errorCode());
                    } catch (RuntimeException ex) {
                        log.error("분석 발행 실패 상태 저장 오류. eventId={}, exception={}",
                                failure.eventId(), ex.getClass().getName());
                    }
                };
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    failureExecutor.execute(recordFailure);
                } else {
                    recordFailure.run();
                }
            });
            return true;
        } catch (RuntimeException ex) {
            log.error("공고 분석 요청 발행 실패. eventId={}, eventType={}, exception={}",
                    envelope.eventId(), envelope.eventType(), ex.getClass().getName());
            return false;
        }
    }
}
