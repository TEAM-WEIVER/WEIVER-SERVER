package com.weiver.auth.service;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.auth.domain.KakaoUnlinkReceipt;
import com.weiver.auth.repository.KakaoUnlinkReceiptRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@Testcontainers
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({KakaoUnlinkInboxService.class, KakaoUnlinkInboxServiceTest.JpaAuditingTestConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class KakaoUnlinkInboxServiceTest {

    private static final String OPERATOR_FIND_FAILURE_SQL = """
            SELECT id, failed_at, failure_code
            FROM kakao_unlink_receipts
            WHERE id = ? AND failed_at IS NOT NULL
            """;

    private static final String OPERATOR_REQUEUE_SQL = """
            UPDATE kakao_unlink_receipts
            SET failed_at = NULL, failure_code = NULL
            WHERE id = ?
              AND failed_at = ?
              AND failure_code IS NOT NULL
            RETURNING id
            """;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired
    private KakaoUnlinkInboxService inbox;

    @Autowired
    private KakaoUnlinkReceiptRepository receipts;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private ApplicantAccountRemovalService accountRemovalService;

    @BeforeEach
    void clearInbox() {
        receipts.deleteAll();
    }

    @Test
    void receivingCommitsTheReceiptBeforeProcessingAndSuccessErasesIt() {
        inbox.accept(123456789L);

        List<KakaoUnlinkReceipt> pending = receipts.findAll();
        assertThat(pending).singleElement().satisfies(receipt -> {
            assertThat(receipt.getKakaoUserId()).isEqualTo(123456789L);
            assertThat(receipt.getFailedAt()).isNull();
        });
        verifyNoInteractions(accountRemovalService);

        inbox.processNext();

        verify(accountRemovalService).handleKakaoUnlink(123456789L, pending.getFirst().getCreateTime());
        assertThat(receipts.findAll()).isEmpty();
    }

    @Test
    void processingRollbackKeepsFailureAndNeverAutomaticallyRetriesIt() {
        inbox.accept(123456789L);
        doAnswer(invocation -> {
            receipts.saveAndFlush(KakaoUnlinkReceipt.builder().kakaoUserId(987654321L).build());
            throw new BusinessException(ErrorCode.KAKAO_PROVIDER_ERROR);
        }).when(accountRemovalService).handleKakaoUnlink(eq(123456789L), any(LocalDateTime.class));

        inbox.processNext();
        inbox.processNext();

        assertThat(receipts.findAll()).singleElement().satisfies(receipt -> {
            assertThat(receipt.getKakaoUserId()).isEqualTo(123456789L);
            assertThat(receipt.getFailedAt()).isNotNull();
            assertThat(receipt.getFailureCode()).isEqualTo("KAKAO_PROVIDER_ERROR");
        });
        verify(accountRemovalService).handleKakaoUnlink(eq(123456789L), any(LocalDateTime.class));
        verifyNoMoreInteractions(accountRemovalService);
    }

    @Test
    void operatorCanRequeueOnlyTheObservedFailureAndPreservesOriginalReceiptTime() {
        inbox.accept(123456789L);
        doThrow(new BusinessException(ErrorCode.KAKAO_PROVIDER_ERROR))
                .doNothing().when(accountRemovalService).handleKakaoUnlink(eq(123456789L), any(LocalDateTime.class));
        inbox.processNext();
        KakaoUnlinkReceipt failed = receipts.findAll().getFirst();
        assertThat(jdbc.queryForList(OPERATOR_FIND_FAILURE_SQL, failed.getId())).singleElement().satisfies(row ->
                assertThat(row).containsEntry("failure_code", "KAKAO_PROVIDER_ERROR").doesNotContainKey("kakao_user_id"));

        assertThat(requeue(failed.getId(), failed.getFailedAt().minusSeconds(1))).isEmpty();
        assertThat(requeue(failed.getId(), failed.getFailedAt())).containsExactly(failed.getId());
        assertThat(requeue(failed.getId(), failed.getFailedAt())).isEmpty();
        assertThat(jdbc.queryForList(OPERATOR_FIND_FAILURE_SQL, failed.getId())).isEmpty();
        assertThat(receipts.findById(failed.getId())).hasValueSatisfying(pending -> {
            assertThat(pending.getFailedAt()).isNull();
            assertThat(pending.getFailureCode()).isNull();
            assertThat(pending.getCreateTime()).isEqualTo(failed.getCreateTime());
        });

        inbox.processNext();

        verify(accountRemovalService, times(2)).handleKakaoUnlink(123456789L, failed.getCreateTime());
        assertThat(receipts.findById(failed.getId())).isEmpty();
    }

    @Test
    void secondWorkerSkipsAReceiptLockedByTheFirstWorker() throws Exception {
        inbox.accept(123456789L);
        CountDownLatch processing = new CountDownLatch(1);
        CountDownLatch complete = new CountDownLatch(1);
        doAnswer(invocation -> {
            processing.countDown();
            assertThat(complete.await(5, SECONDS)).isTrue();
            return null;
        }).when(accountRemovalService).handleKakaoUnlink(eq(123456789L), any(LocalDateTime.class));

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> first = executor.submit(inbox::processNext);
            try {
                assertThat(processing.await(5, SECONDS)).isTrue();
                executor.submit(inbox::processNext).get(2, SECONDS);
            } finally {
                complete.countDown();
            }
            first.get(5, SECONDS);
        }
        assertThat(receipts.findAll()).isEmpty();
        verify(accountRemovalService).handleKakaoUnlink(eq(123456789L), any(LocalDateTime.class));
        verifyNoMoreInteractions(accountRemovalService);
    }

    private List<Long> requeue(Long receiptId, Instant expectedFailedAt) {
        return jdbc.queryForList(OPERATOR_REQUEUE_SQL, Long.class, receiptId, expectedFailedAt.atOffset(ZoneOffset.UTC));
    }

    @TestConfiguration
    @EnableJpaAuditing
    static class JpaAuditingTestConfig {

        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManager entityManager) {
            return new JPAQueryFactory(entityManager);
        }
    }
}
