package com.weiver.jobposting.service;

import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.repository.PostingAnalysisCheckRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PostingAnalysisCheckSchedulerTest {

    @EnableScheduling
    @Import(PostingAnalysisCheckScheduler.class)
    static class TestScheduling {}

    private final PostingAnalysisAttemptService attempts = mock(PostingAnalysisAttemptService.class);
    private final DomainEventPublisher publisher = mock(DomainEventPublisher.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestScheduling.class)
            .withBean(PostingAnalysisAttemptService.class, () -> attempts)
            .withBean(PostingAnalysisReconciliationService.class, () -> mock(PostingAnalysisReconciliationService.class))
            .withBean(PostingAnalysisCheckRepository.class, () -> mock(PostingAnalysisCheckRepository.class))
            .withBean(DomainEventPublisher.class, () -> publisher);

    @Test
    void noIntervalDisablesScheduling() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(PostingAnalysisCheckScheduler.class);
            verifyNoInteractions(attempts, publisher);
        });
    }

    @Test
    void scheduledScanChecksDocumentsEvenIfJdScanFails() {
        when(attempts.findDelayedAttempts(eq(Stage.JD), any())).thenThrow(new IllegalStateException());
        runner.withPropertyValues("weiver.posting-analysis.recovery.check-interval=PT1M",
                        "weiver.posting-analysis.recovery.check-ttl=PT2M")
                .run(context -> {
                    assertThat(context).hasSingleBean(PostingAnalysisCheckScheduler.class);
                    verify(attempts, timeout(3000)).findDelayedAttempts(eq(Stage.DOCUMENT), any());
                    verify(attempts).findDelayedAttempts(eq(Stage.JD), any());
                    verifyNoInteractions(publisher);
                });
    }
}
