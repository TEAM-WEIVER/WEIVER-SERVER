package com.weiver.portfolio.service;

import com.weiver.jobposting.service.ApplicantJobPostingService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApplicationPortfolioLockTest {
    @Mock ApplicantJobPostingService postings;
    @Mock PlatformTransactionManager transactions;
    @InjectMocks ApplicationPortfolioService portfolios;

    @Test
    void firstReadInWriteTransactionLocksPosting() {
        var locked = new IllegalStateException("편집 잠금");
        when(postings.requireOwnedPostingForDocumentEdit("owner", "posting")).thenThrow(locked);
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThatThrownBy(() -> portfolios.delete("owner", "posting")).isSameAs(locked);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(postings, never()).requireOwnedPosting(anyString(), anyString());
    }
}
