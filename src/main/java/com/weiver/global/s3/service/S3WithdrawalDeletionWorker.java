package com.weiver.global.s3.service;

import com.weiver.global.s3.domain.S3WithdrawalDeletion;
import com.weiver.global.s3.repository.S3WithdrawalDeletionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class S3WithdrawalDeletionWorker {

    private final S3WithdrawalDeletionRepository deletions;
    private final S3WithdrawalEraser eraser;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void processNext() {
        deletions.lockNextPending().ifPresent(this::erase);
    }

    private void erase(S3WithdrawalDeletion deletion) {
        try {
            eraser.erase(deletion.getBucket(), deletion.getObjectKey());
        } catch (RuntimeException failure) {
            String errorType = failure.getClass().getSimpleName();
            deletion.markFailed(Instant.now(), errorType);
            log.error("탈퇴 S3 객체 파기 실패 deletionId={} errorType={}", deletion.getId(), errorType);
            return;
        }
        // 완료한 객체 경로를 보관하지 않는다.
        deletions.delete(deletion);
    }
}
