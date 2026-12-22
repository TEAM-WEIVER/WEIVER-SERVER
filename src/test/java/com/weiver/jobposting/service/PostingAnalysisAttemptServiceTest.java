package com.weiver.jobposting.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckRequestedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingAnalysisActionDecision;
import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.lenient;

/**
 * 공고별 분석 실패 원인 분류, 단계별 지연 기준 설정, 재시도 자격·편집 잠금 상태 표, 발행 실패 보상 헬퍼,
 * 그리고 대조 계약 초안 직렬화를 단위로 검증한다.
 */
@ExtendWith(MockitoExtension.class)
class PostingAnalysisAttemptServiceTest {

    private static final long POSTING_ID = 10L;
    private static final String POSTING_PUBLIC_ID = "posting-public-1";
    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-12-17T10:00:00+09:00");

    @Mock
    private ApplicantJobPostingRepository postings;
    @Mock
    private PostingAnalysisAttemptRepository attempts;
    @Mock
    private PostingJdAnalysisRepository jdAnalyses;
    @Mock
    private PostingDocumentAnalysisRepository documents;
    @Mock
    private PostingDocumentSubmissionRepository submissions;
    @Mock
    private DomainEventPublisher domainEventPublisher;

    @Mock
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private PostingAnalysisRecoveryProperties properties;
    private PostingAnalysisAttemptService service;
    private ApplicantJobPosting posting;

    @BeforeEach
    void setUp() {
        properties = new PostingAnalysisRecoveryProperties(Duration.ofMinutes(5), Duration.ofMinutes(10), false);
        service = new PostingAnalysisAttemptService(
                postings, attempts, jdAnalyses, documents, submissions, properties, transactionManager);
        posting = ApplicantJobPosting.builder()
                .jobPostingId(POSTING_ID)
                .publicId(POSTING_PUBLIC_ID)
                .jdVersion(1)
                .companyName("회사")
                .positionName("백엔드")
                .description("공고")
                .build();
        lenient().when(attempts.findByPostingIdAndStageAndAcceptedTrue(any(), any())).thenReturn(Optional.empty());
        lenient().when(attempts.findAcceptedEventId(any(), any())).thenReturn(Optional.empty());
        lenient().when(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(any(), any())).thenReturn(Optional.empty());
        lenient().when(attempts.existsByPostingIdAndStageAndStatus(any(), any(), any())).thenReturn(false);
        lenient().when(jdAnalyses.findFirstByPosting_JobPostingIdOrderByJdAnalysisIdDesc(POSTING_ID))
                .thenReturn(Optional.empty());
        lenient().when(documents.findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(POSTING_ID))
                .thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("실패 원인 분류는 발행 오류, 서버 수락 거절, 대조 유실, AI 명시적 실패를 명확히 구분한다")
    void failureCause_ClassifiesAllCategories() {
        // when / then
        assertThat(PostingAnalysisFailureCause.fromErrorStage(PostingAnalysisAttempt.EVENT_PUBLISH_STAGE))
                .isEqualTo(PostingAnalysisFailureCause.PUBLISH_FAILED);
        assertThat(PostingAnalysisFailureCause.fromErrorStage(PostingDocumentAnalysis.RESULT_ACCEPTANCE_STAGE))
                .isEqualTo(PostingAnalysisFailureCause.RESULT_REJECTED);
        assertThat(PostingAnalysisFailureCause.fromErrorStage(PostingAnalysisAttempt.RECOVERY_RECONCILIATION_STAGE))
                .isEqualTo(PostingAnalysisFailureCause.RECONCILIATION_MISSING);
        assertThat(PostingAnalysisFailureCause.fromErrorStage("PORTFOLIO_DOWNLOAD"))
                .isEqualTo(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE);
        assertThat(PostingAnalysisFailureCause.fromErrorStage(null))
                .isEqualTo(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE);
    }

    @Test
    @DisplayName("지연 기준 미설정 시 임의 타임아웃을 적용하지 않고, 0 이하 기준은 거부한다")
    void recoveryProperties_RejectsNonPositiveAndAllowsUnconfigured() {
        // given
        PostingAnalysisRecoveryProperties unconfigured = PostingAnalysisRecoveryProperties.unconfigured();
        PostingAnalysisRecoveryProperties invalid = new PostingAnalysisRecoveryProperties(
                Duration.ZERO, Duration.ofSeconds(-1), false);

        // when / then
        assertThat(unconfigured.delayThreshold(Stage.JD)).isEmpty();
        assertThat(unconfigured.delayThreshold(Stage.DOCUMENT)).isEmpty();
        assertThat(unconfigured.computeDeadline(Stage.JD, BASE)).isEmpty();
        assertThat(unconfigured.treatNotFoundAsFailed()).isFalse();

        assertThatThrownBy(() -> invalid.delayThreshold(Stage.JD))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> invalid.delayThreshold(Stage.DOCUMENT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("분석 미시작 상태는 START_JD이고 공고·서류 모두 편집 가능하다")
    void eligibility_NotStarted() {
        // when
        PostingAnalysisEligibility eligibility = service.evaluateEligibility(posting, BASE);

        // then
        assertThat(eligibility.allowed()).isTrue();
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.START_JD);
        assertThat(eligibility.targetStage()).isEqualTo(Stage.JD);
        assertThat(eligibility.postingLocked()).isFalse();
        assertThat(eligibility.documentLocked()).isFalse();
        assertThat(eligibility.delayStatus()).isEqualTo(PostingAnalysisDelayStatus.NOT_IN_PROGRESS);
    }

    @Test
    @DisplayName("JD 진행 중은 BLOCKED_IN_PROGRESS, 지연 초과 시 BLOCKED_RESPONSE_DELAYED이며 공고·서류 모두 잠긴다")
    void eligibility_JdInProgressAndDelayed() {
        // given
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-1", BASE);
        PostingAnalysisAttempt attempt = PostingAnalysisAttempt.first(jd, null, BASE.plusMinutes(5));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(POSTING_ID, Stage.JD))
                .willReturn(Optional.of(attempt));

        // when
        PostingAnalysisEligibility normal = service.evaluateEligibility(posting, BASE.plusMinutes(4));
        PostingAnalysisEligibility delayed = service.evaluateEligibility(posting, BASE.plusMinutes(5));

        // then
        assertThat(normal.allowed()).isFalse();
        assertThat(normal.decision()).isEqualTo(PostingAnalysisActionDecision.BLOCKED_IN_PROGRESS);
        assertThat(normal.delayStatus()).isEqualTo(PostingAnalysisDelayStatus.WITHIN_THRESHOLD);
        assertThat(normal.postingLocked()).isTrue();
        assertThat(normal.documentLocked()).isTrue();

        assertThat(delayed.allowed()).isFalse();
        assertThat(delayed.decision()).isEqualTo(PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED);
        assertThat(delayed.delayStatus()).isEqualTo(PostingAnalysisDelayStatus.DELAYED);
        assertThat(delayed.postingLocked()).isTrue();
        assertThat(delayed.documentLocked()).isTrue();
        assertThat(delayed.activeAttemptEventId()).isEqualTo("jd-1");
    }

    @Test
    @DisplayName("JD 실패 확정 시 RETRY_JD이며 공고·서류 모두 편집 가능하고 실패 원인을 구분한다")
    void eligibility_JdFailedIsRetryableAndUnlocked() {
        // given
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-1", BASE);
        PostingAnalysisAttempt attempt = PostingAnalysisAttempt.first(jd, null, BASE.plusMinutes(5));
        jd.fail(PostingAnalysisAttempt.EVENT_PUBLISH_STAGE, PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE,
                BASE.plusSeconds(1));
        attempt.finishJd(false);
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(POSTING_ID, Stage.JD))
                .willReturn(Optional.of(attempt));

        // when
        PostingAnalysisEligibility eligibility = service.evaluateEligibility(posting, BASE.plusMinutes(1));

        // then
        assertThat(eligibility.allowed()).isTrue();
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(eligibility.targetStage()).isEqualTo(Stage.JD);
        assertThat(eligibility.postingLocked()).isFalse();
        assertThat(eligibility.documentLocked()).isFalse();
        assertThat(eligibility.lastFailureCause()).isEqualTo(PostingAnalysisFailureCause.PUBLISH_FAILED);
    }

    @Test
    @DisplayName("JD INSUFFICIENT 성공 후 서류 실패 시 공고는 잠기고 서류만 보완·재시도하며 기존 JD를 재사용한다")
    void eligibility_JdInsufficientSuccessAndDocumentFailed() {
        // given
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-1", BASE);
        PostingAnalysisAttempt jdAttempt = PostingAnalysisAttempt.first(jd, null, BASE.plusMinutes(5));
        jd.succeed(JdStatus.INSUFFICIENT, null, BASE.plusSeconds(10));
        jdAttempt.finishJd(true);

        PostingDocumentSubmission submission = PostingDocumentSubmission.submit(
                posting, 1, Map.of(), "hash-1", "portfolios/a.pdf", BASE);
        PostingDocumentAnalysis doc = PostingDocumentAnalysis.request(
                submission, jd, "doc-1", BASE.plusSeconds(11), BASE.plusMinutes(10));
        PostingAnalysisAttempt docAttempt = PostingAnalysisAttempt.first(doc);
        doc.rejectSuccess("JOB_ROLE_UNRESOLVED", null, null, "pdf", null, BASE.plusSeconds(20));
        docAttempt.finishDocument(doc, false);

        given(attempts.findByPostingIdAndStageAndAcceptedTrue(POSTING_ID, Stage.JD))
                .willReturn(Optional.of(jdAttempt));
        given(attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(POSTING_ID, Stage.DOCUMENT))
                .willReturn(Optional.of(docAttempt));

        // when
        PostingAnalysisEligibility eligibility = service.evaluateEligibility(posting, BASE.plusMinutes(1));

        // then
        assertThat(eligibility.allowed()).isTrue();
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);
        assertThat(eligibility.targetStage()).isEqualTo(Stage.DOCUMENT);
        assertThat(eligibility.reusesAcceptedJd()).isTrue();
        assertThat(eligibility.acceptedJd().eventId()).isEqualTo("jd-1");
        assertThat(eligibility.acceptedJd().jdStatus()).isEqualTo(JdStatus.INSUFFICIENT);
        assertThat(eligibility.postingLocked()).isTrue();
        assertThat(eligibility.documentLocked()).isFalse();
        assertThat(eligibility.lastFailureCause()).isEqualTo(PostingAnalysisFailureCause.RESULT_REJECTED);
        assertThat(eligibility.lastErrorCode()).isEqualTo("JOB_ROLE_UNRESOLVED");
    }

    @Test
    @DisplayName("두 단계 모두 최초 성공하면 BLOCKED_ALREADY_COMPLETED이고 공고·서류 모두 잠긴다")
    void eligibility_CompletedLocksBothAndBlocksReanalysis() {
        // given
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-1", BASE);
        PostingAnalysisAttempt jdAttempt = PostingAnalysisAttempt.first(jd, null);
        jd.succeed(JdStatus.OK, null, BASE.plusSeconds(5));
        jdAttempt.finishJd(true);

        given(attempts.findByPostingIdAndStageAndAcceptedTrue(POSTING_ID, Stage.JD))
                .willReturn(Optional.of(jdAttempt));
        given(attempts.findAcceptedEventId(POSTING_ID, Stage.DOCUMENT.name()))
                .willReturn(Optional.of("doc-1"));

        // when
        PostingAnalysisEligibility eligibility = service.evaluateEligibility(posting, BASE.plusMinutes(1));

        // then
        assertThat(eligibility.allowed()).isFalse();
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.BLOCKED_ALREADY_COMPLETED);
        assertThat(eligibility.targetStage()).isNull();
        assertThat(eligibility.postingLocked()).isTrue();
        assertThat(eligibility.documentLocked()).isTrue();
        assertThat(eligibility.acceptedDocumentEventId()).isEqualTo("doc-1");
    }

    @Test
    @DisplayName("발행 헬퍼는 동기 전송 실패 시 실패 보상 후 false를 반환한다")
    void publishHelper_MarksFailedOnSyncException() {
        // given
        PostingAnalysisAttemptService mockAttemptService = org.mockito.Mockito.mock(PostingAnalysisAttemptService.class);
        PostingAnalysisPublishHelper helper = new PostingAnalysisPublishHelper(domainEventPublisher, mockAttemptService);
        EventEnvelope<Map<String, Object>> envelope = EventEnvelope.request(
                EventType.POSTING_JD_ANALYSIS_REQUESTED, Map.of("posting_public_id", POSTING_PUBLIC_ID), "evt-fail");

        willAnswer(invocation -> {
            Consumer<DomainEventPublisher.PublishFailure> callback = invocation.getArgument(1);
            callback.accept(new DomainEventPublisher.PublishFailure("evt-fail", "BROKER_SEND_FAILED", "AmqpException"));
            throw new IllegalStateException("broker unreachable");
        }).given(domainEventPublisher).publish(any(), any());

        // when
        boolean sent = helper.publishNow(envelope);

        // then
        assertThat(sent).isFalse();
        then(mockAttemptService).should().markPublishFailed("evt-fail", "BROKER_SEND_FAILED");
    }

    @Test
    @DisplayName("AI 상태 대조 계약 초안 DTO는 snake_case 필드로 직렬화·역직렬화된다")
    void draftReconciliationContract_SerializesWithSnakeCase() throws Exception {
        // given
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        PostingAnalysisStatusCheckRequestedData request = new PostingAnalysisStatusCheckRequestedData(
                "orig-1", "DOCUMENT", 42L, POSTING_PUBLIC_ID, 1, 2, BASE);
        PostingAnalysisStatusCheckCompletedData completed = PostingAnalysisStatusCheckCompletedData.documentOutcome(
                "orig-1",
                PostingAnalysisStatusCheckCompletedData.LookupStatus.SUCCEEDED,
                new PostingDocumentAnalysisCompletedData(
                        42L, POSTING_PUBLIC_ID, 1, 2,
                        PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED,
                        null, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null));

        // when
        JsonNode requestNode = mapper.readTree(mapper.writeValueAsString(request));
        JsonNode completedNode = mapper.readTree(mapper.writeValueAsString(completed));
        PostingAnalysisStatusCheckCompletedData restored = mapper.treeToValue(
                completedNode, PostingAnalysisStatusCheckCompletedData.class);

        // then
        assertThat(requestNode.path("original_event_id").asText()).isEqualTo("orig-1");
        assertThat(requestNode.path("applicant_id").asLong()).isEqualTo(42L);
        assertThat(requestNode.path("posting_public_id").asText()).isEqualTo(POSTING_PUBLIC_ID);
        assertThat(requestNode.path("jd_version").asInt()).isEqualTo(1);
        assertThat(requestNode.path("submission_version").asInt()).isEqualTo(2);
        assertThat(completedNode.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(completedNode.at("/document_result/job").asText()).isEqualTo("DEVELOPER");
        assertThat(restored).isEqualTo(completed);
    }

    @Test
    @DisplayName("기본 NoOp 대조 어댑터는 외부 호출 없이 LOOKUP_UNAVAILABLE을 반환한다")
    void noOpLookupClient_ReturnsUnavailableWithoutExternalCall() {
        // given
        NoOpPostingAnalysisStatusLookupClient client = new NoOpPostingAnalysisStatusLookupClient();
        PostingAnalysisStatusCheckRequestedData request = new PostingAnalysisStatusCheckRequestedData(
                "orig-1", "JD", 1L, POSTING_PUBLIC_ID, 1, null, BASE);

        // when
        PostingAnalysisStatusCheckCompletedData response = client.lookup(request);

        // then
        assertThat(response.status()).isEqualTo(PostingAnalysisStatusCheckCompletedData.LookupStatus.LOOKUP_UNAVAILABLE);
        assertThat(response.originalEventId()).isEqualTo("orig-1");
        assertThat(response.stage()).isEqualTo("JD");
        assertThat(response.failureReason()).isNotBlank();
    }
}
