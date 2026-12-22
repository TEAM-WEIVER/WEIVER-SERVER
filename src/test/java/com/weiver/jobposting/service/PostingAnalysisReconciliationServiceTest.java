package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData.LookupStatus;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationOutcome;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationResult;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * AI 대조 정책 플래그(treatNotFoundAsFailed), 비동기 대조 회신 직접 반영(applyReconciledResponse),
 * 미설정 타임아웃에서의 지연 생략을 단위로 검증한다.
 */
@ExtendWith(MockitoExtension.class)
class PostingAnalysisReconciliationServiceTest {

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-12-17T10:00:00+09:00");

    @Mock
    private ApplicantJobPostingRepository postings;
    @Mock
    private PostingAnalysisAttemptRepository attempts;
    @Mock
    private PostingJdAnalysisRepository jdAnalyses;
    @Mock
    private PostingDocumentAnalysisRepository documentAnalyses;
    @Mock
    private PostingDocumentSubmissionRepository submissions;
    @Mock
    private PostingJdAnalysisService jdAnalysisService;
    @Mock
    private PostingDocumentAnalysisResultService documentResultService;
    @Mock
    private PostingAnalysisAttemptService attemptService;
    @Mock
    private PostingAnalysisStatusLookupClient lookupClient;
    @Mock
    private PlatformTransactionManager transactionManager;

    private ApplicantJobPosting posting;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Applicant applicant = Applicant.builder().applicantId(1L).publicId("app-1").build();
        posting = ApplicantJobPosting.builder()
                .jobPostingId(10L)
                .publicId("posting-1")
                .applicant(applicant)
                .jdVersion(1)
                .companyName("회사")
                .positionName("직무")
                .description("본문")
                .build();
        lenient().when(postings.findById(10L)).thenReturn(Optional.of(posting));
        lenient().when(postings.findByIdForUpdate(10L)).thenReturn(Optional.of(posting));
        lenient().when(attemptService.acceptedEventId(any(), any())).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("treatNotFoundAsFailed=true 정책이면 JD·서류 모두 NOT_FOUND 대조 시 RECONCILIATION_MISSING으로 실패 확정한다")
    void treatNotFoundAsFailedTrue_MarksBothStagesFailed() {
        // given
        PostingAnalysisReconciliationService service = createService(
                new PostingAnalysisRecoveryProperties(Duration.ofMinutes(5), Duration.ofMinutes(10), true));

        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-nf", BASE);
        PostingAnalysisAttempt jdAttempt = PostingAnalysisAttempt.first(jd, null, BASE.plusMinutes(5));
        given(attempts.findPostingIdByEventId("jd-nf")).willReturn(Optional.of(10L));
        given(attempts.findByEventId("jd-nf")).willReturn(Optional.of(jdAttempt));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(10L, Stage.JD)).willReturn(Optional.of(jdAttempt));
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(10L, 1)).willReturn(Optional.of(jd));

        // when: JD 비동기 대조 회신 NOT_FOUND 직접 반영
        ReconciliationResult jdResult = service.applyReconciledResponse(
                PostingAnalysisStatusCheckCompletedData.notFound("jd-nf", "JD"), BASE.plusMinutes(6));

        // then
        assertThat(jdResult.outcome()).isEqualTo(ReconciliationOutcome.CONFIRMED_NOT_FOUND_FAILED);
        assertThat(jd.isFailed()).isTrue();
        assertThat(jdAttempt.failureCause()).contains(PostingAnalysisFailureCause.RECONCILIATION_MISSING);
        assertThat(jdAttempt.getErrorCode()).isEqualTo(PostingAnalysisAttempt.AI_REQUEST_NOT_FOUND_CODE);

        // given: 서류 시도
        PostingJdAnalysis succeededJd = new PostingJdAnalysis(posting, 1, "jd-ok", BASE);
        succeededJd.succeed(JdStatus.OK, null, BASE.plusSeconds(10));
        PostingDocumentSubmission sub = PostingDocumentSubmission.submit(posting, 1, Map.of(), "hash", null, BASE);
        PostingDocumentAnalysis doc = PostingDocumentAnalysis.request(sub, succeededJd, "doc-nf", BASE, BASE.plusMinutes(10));
        PostingAnalysisAttempt docAttempt = PostingAnalysisAttempt.first(doc);
        given(attempts.findPostingIdByEventId("doc-nf")).willReturn(Optional.of(10L));
        given(attempts.findByEventId("doc-nf")).willReturn(Optional.of(docAttempt));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(10L, Stage.DOCUMENT)).willReturn(Optional.of(docAttempt));
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(10L)).willReturn(Optional.of(sub));
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(10L, 1, 1))
                .willReturn(Optional.of(doc));

        // when: 서류 비동기 대조 회신 NOT_FOUND 직접 반영
        ReconciliationResult docResult = service.applyReconciledResponse(
                PostingAnalysisStatusCheckCompletedData.notFound("doc-nf", "DOCUMENT"), BASE.plusMinutes(11));

        // then
        assertThat(docResult.outcome()).isEqualTo(ReconciliationOutcome.CONFIRMED_NOT_FOUND_FAILED);
        assertThat(doc.isFailed()).isTrue();
        assertThat(docAttempt.failureCause()).contains(PostingAnalysisFailureCause.RECONCILIATION_MISSING);
        assertThat(docAttempt.getErrorCode()).isEqualTo(PostingAnalysisAttempt.AI_REQUEST_NOT_FOUND_CODE);
    }

    @Test
    @DisplayName("대조 회신의 stage나 portfolio_status 형식이 잘못되면 상태를 바꾸지 않고 LOOKUP_FAILED_DEFERRED로 보류한다")
    void applyReconciledResponse_DefersOnMalformedPayload() {
        // given
        PostingAnalysisReconciliationService service = createService(
                new PostingAnalysisRecoveryProperties(Duration.ofMinutes(5), Duration.ofMinutes(10), false));
        PostingJdAnalysis succeededJd = new PostingJdAnalysis(posting, 1, "jd-ok", BASE);
        succeededJd.succeed(JdStatus.OK, null, BASE.plusSeconds(10));
        PostingDocumentSubmission sub = PostingDocumentSubmission.submit(posting, 1, Map.of(), "hash", null, BASE);
        PostingDocumentAnalysis doc = PostingDocumentAnalysis.request(sub, succeededJd, "doc-1", BASE, BASE.plusMinutes(10));
        PostingAnalysisAttempt docAttempt = PostingAnalysisAttempt.first(doc);
        given(attempts.findPostingIdByEventId("doc-1")).willReturn(Optional.of(10L));
        given(attempts.findByEventId("doc-1")).willReturn(Optional.of(docAttempt));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(10L, Stage.DOCUMENT)).willReturn(Optional.of(docAttempt));
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(10L)).willReturn(Optional.of(sub));

        // when: 잘못된 stage / 허용되지 않은 portfolio_status
        ReconciliationResult stageMismatch = service.applyReconciledResponse(
                PostingAnalysisStatusCheckCompletedData.inProgress("doc-1", "JD"), BASE.plusMinutes(12));
        ReconciliationResult invalidPortfolio = service.applyReconciledResponse(
                PostingAnalysisStatusCheckCompletedData.documentOutcome("doc-1", LookupStatus.SUCCEEDED,
                        new PostingDocumentAnalysisCompletedData(1L, "posting-1", 1, 1,
                                PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                                "DEVELOPER", "BACKEND", "invalid_enum", null)),
                BASE.plusMinutes(12));

        // then
        assertThat(stageMismatch.outcome()).isEqualTo(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED);
        assertThat(invalidPortfolio.outcome()).isEqualTo(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED);
        assertThat(docAttempt.isRequested()).isTrue();
        assertThat(doc.isRequested()).isTrue();
    }

    @Test
    @DisplayName("지연 기준이 미설정(unconfigured)이고 명시적 deadlineAt도 없으면 대조를 호출하지 않고 SKIPPED_NOT_DELAYED를 반환한다")
    void unconfiguredThreshold_SkipsLookupWithoutDeadline() {
        // given
        PostingAnalysisReconciliationService service = createService(PostingAnalysisRecoveryProperties.unconfigured());
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-no-deadline", BASE);
        PostingAnalysisAttempt jdAttempt = PostingAnalysisAttempt.first(jd, null, null);
        given(attempts.findByEventId("jd-no-deadline")).willReturn(Optional.of(jdAttempt));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(10L, Stage.JD)).willReturn(Optional.of(jdAttempt));

        // when
        ReconciliationResult result = service.reconcileDelayedAttempt("jd-no-deadline", BASE.plusHours(5));

        // then
        assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.SKIPPED_NOT_DELAYED);
        verify(lookupClient, never()).lookup(any());
    }

    private PostingAnalysisReconciliationService createService(PostingAnalysisRecoveryProperties properties) {
        return new PostingAnalysisReconciliationService(
                postings, attempts, jdAnalyses, documentAnalyses, submissions,
                jdAnalysisService, documentResultService, attemptService,
                lookupClient, properties, transactionManager);
    }
}
