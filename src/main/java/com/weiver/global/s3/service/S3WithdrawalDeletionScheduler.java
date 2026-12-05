package com.weiver.global.s3.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class S3WithdrawalDeletionScheduler {

    private final S3WithdrawalDeletionWorker worker;

    @Scheduled(fixedDelay = 1000)
    public void processNext() {
        worker.processNext();
    }
}
