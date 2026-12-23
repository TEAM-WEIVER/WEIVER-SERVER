package com.weiver.jobposting.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.event.handler.PostingAnalysisStatusCheckCompletedHandler;
import com.weiver.jobposting.repository.PostingAnalysisCheckRepository;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationOutcome;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PostingAnalysisCheckBoundaryTest {
    private final PostingAnalysisCheckRepository checks = mock(PostingAnalysisCheckRepository.class);
    private final PostingAnalysisReconciliationService service = mock(PostingAnalysisReconciliationService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PostingAnalysisStatusCheckCompletedHandler handler =
            new PostingAnalysisStatusCheckCompletedHandler(mapper, checks, service);

    @Test
    void emptyVersionCannotBypassJdVersionCheck() throws Exception {
        var response = responseWithResult("{\"jd_version\":\"\",\"outcome\":\"SUCCEEDED\"}");
        assertThatThrownBy(() -> handler.handle(response)).isInstanceOf(NonRetryableEventException.class);
        verifyNoInteractions(service);
    }

    @Test
    void invalidTerminalReplyUsesExistingInvalidMessageHandling() throws Exception {
        var response = responseWithResult("{\"outcome\":\"FAILED\"}");
        when(service.applyReconciledResponse(any(), any())).thenReturn(new ReconciliationResult(
                ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, "original", Stage.JD, "INVALID_JD_RECONCILED_PAYLOAD"));
        assertThatThrownBy(() -> handler.handle(response)).isInstanceOf(NonRetryableEventException.class);
    }

    private EventEnvelope<JsonNode> responseWithResult(String result) throws Exception {
        when(checks.matches("JD", "original", "check")).thenReturn(true);
        return EventEnvelope.result(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, mapper.readTree("""
                {"original_event_id":"original","stage":"JD","status":"SUCCEEDED","jd_result":%s}
                """.formatted(result)), "reply", "check");
    }

    @Test
    void pendingLookupSkipsSecondDatabaseCheck() {
        var attempts = mock(PostingAnalysisAttemptService.class);
        var publisher = mock(DomainEventPublisher.class);
        var now = OffsetDateTime.now();
        var delayed = new PostingAnalysisAttemptService.DelayedAttemptSnapshot(
                1L, 1L, Stage.JD, 1, null, "original", now.minusHours(1), now, Duration.ofHours(1));
        when(attempts.findDelayedAttempts(Stage.JD, now)).thenReturn(List.of(delayed));
        var ttl = Duration.ofMinutes(3);
        when(checks.reserve(eq("JD"), eq("original"), anyString(), eq(ttl))).thenReturn(false);
        var scheduler = new PostingAnalysisCheckScheduler(attempts, service, checks, publisher,
                new PostingAnalysisCheckScheduler.Settings(Duration.ofMinutes(1), ttl));
        scheduler.scan(Stage.JD, now);
        verifyNoInteractions(service, publisher);
    }
}
