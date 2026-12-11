package com.weiver.auth.service;

import com.weiver.auth.domain.KakaoUnlinkReceipt;
import com.weiver.auth.repository.KakaoUnlinkReceiptRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

@Service
@Slf4j
public class KakaoUnlinkInboxService {

    private final KakaoUnlinkReceiptRepository receipts;
    private final ApplicantAccountRemovalService accountRemovalService;
    private final TransactionTemplate accountTransaction;

    public KakaoUnlinkInboxService(KakaoUnlinkReceiptRepository receipts,
                                  ApplicantAccountRemovalService accountRemovalService,
                                  PlatformTransactionManager transactionManager) {
        this.receipts = receipts;
        this.accountRemovalService = accountRemovalService;
        this.accountTransaction = new TransactionTemplate(transactionManager);
        accountTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public void accept(Long kakaoUserId) {
        receipts.save(KakaoUnlinkReceipt.builder().kakaoUserId(kakaoUserId).build());
    }

    @Transactional
    public void processNext() {
        receipts.lockNextPending().ifPresent(this::process);
    }

    private void process(KakaoUnlinkReceipt receipt) {
        try {
            // 수신함 행 잠금을 유지해 회원 처리의 롤백과 실패 기록을 다른 트랜잭션에서 처리한다.
            accountTransaction.executeWithoutResult(status ->
                    accountRemovalService.handleKakaoUnlink(receipt.getKakaoUserId(), receipt.getCreateTime()));
        } catch (RuntimeException failure) {
            ErrorCode errorCode = failure instanceof BusinessException businessFailure
                    ? businessFailure.getCode() : ErrorCode.INTERNAL_SERVER_ERROR;
            receipt.markFailed(errorCode.name(), Instant.now());
            log.error("카카오 연결 해제 웹훅 처리 실패 receiptId={} errorCode={} type={}",
                    receipt.getId(), errorCode, failure.getClass().getSimpleName());
            return;
        }
        receipts.delete(receipt);
    }
}
