package com.weiver.jobposting.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.event.config.RabbitMessageConfig;
import com.weiver.global.event.config.RabbitMqProperties;
import com.weiver.global.event.config.RabbitTopologyConfig;
import com.weiver.global.event.consumer.DomainEventDispatcher;
import com.weiver.global.event.consumer.DomainEventListener;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventRoutingKeys;
import com.weiver.global.event.validation.EventEnvelopeValidator;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData.LookupStatus;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckRequestedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisRequestedData;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingJdAnalysisRequestedData;
import com.weiver.jobposting.event.handler.PostingAnalysisStatusCheckCompletedHandler;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisCheckRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingAnalysisAttemptService.DelayedAttemptSnapshot;
import com.weiver.jobposting.service.PostingAnalysisAttemptService.PublishFailureResult;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationOutcome;
import com.weiver.jobposting.service.PostingAnalysisReconciliationService.ReconciliationResult;
import com.weiver.jobposting.type.PostingAnalysisActionDecision;
import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 격리된 PostgreSQL 15 · RabbitMQ 4.2 컨테이너에서 이슈 #207 실패 복구·재시도 자격·응답 지연 감지·
 * AI 결과 대조 재사용·발행 실패 보상·동시성 및 #260 정합성을 검증한다.
 *
 * <p>외부 AI 결과 대조 계약은 미확정이므로 실제 외부 발행을 하지 않고 테스트 대역({@link StubLookupClient})으로
 * 독립 검증한다. 실제 완료 이벤트는 RabbitMQ domain.events 익스체인지를 통해 {@link DomainEventListener}가 소비한다.
 */
@SpringBootTest(classes = PostingAnalysisRecoveryIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.config.location=optional:classpath:/posting-analysis-recovery-test.yaml",
                "spring.profiles.active=local",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "spring.rabbitmq.publisher-confirm-type=correlated",
                "spring.rabbitmq.publisher-returns=true",
                "weiver.rabbitmq.domain-exchange=domain.events",
                "weiver.rabbitmq.dead-letter-exchange=domain.events.dlx",
                "weiver.rabbitmq.spring-queue=spring.domain.events.queue",
                "weiver.rabbitmq.spring-dlq=spring.domain.events.dlq",
                "weiver.rabbitmq.ai-queue=ai.domain.events.queue",
                "weiver.rabbitmq.ai-dlq=ai.domain.events.dlq",
                "weiver.posting-analysis.recovery.check-interval=1m",
                "weiver.posting-analysis.recovery.check-ttl=3m",
                "weiver.posting-analysis.recovery.jd-delay-threshold=5m",
                "weiver.posting-analysis.recovery.document-delay-threshold=10m",
                "weiver.posting-analysis.recovery.treat-not-found-as-failed=false"
        })
class PostingAnalysisRecoveryIntegrationTest {

    static class StubLookupClient implements PostingAnalysisStatusLookupClient {
        private final AtomicReference<Function<PostingAnalysisStatusCheckRequestedData, PostingAnalysisStatusCheckCompletedData>>
                handler = new AtomicReference<>(req -> PostingAnalysisStatusCheckCompletedData.unavailable(
                        req.originalEventId(), req.stage(), "UNSTUBBED"));

        void stub(Function<PostingAnalysisStatusCheckRequestedData, PostingAnalysisStatusCheckCompletedData> fn) {
            handler.set(fn);
        }

        void reset() {
            handler.set(req -> PostingAnalysisStatusCheckCompletedData.unavailable(
                    req.originalEventId(), req.stage(), "UNSTUBBED"));
        }

        @Override
        public PostingAnalysisStatusCheckCompletedData lookup(PostingAnalysisStatusCheckRequestedData request) {
            return handler.get().apply(request);
        }
    }

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties({RabbitMqProperties.class, PostingAnalysisRecoveryProperties.class})
    @Import({
            PostingAnalysisCheckScheduler.class,
            PostingAnalysisCheckRepository.class,
            PostingAnalysisStatusCheckCompletedHandler.class,
            PostingAnalysisAttemptService.class,
            PostingAnalysisPublishHelper.class,
            PostingEditLockService.class,
            PostingAnalysisReconciliationService.class,
            PostingJdAnalysisService.class,
            PostingJdAnalysisCompletedHandler.class,
            PostingDocumentAnalysisRequestService.class,
            PostingDocumentAnalysisResultService.class,
            PostingDocumentAnalysisCompletedHandler.class,
            PostingDocumentSnapshotService.class,
            InterviewReadinessService.class,
            ApplicantJobPostingService.class,
            ApplicantProvider.class,
            RabbitTopologyConfig.class,
            RabbitMessageConfig.class,
            DomainEventPublisher.class,
            DomainEventListener.class,
            DomainEventDispatcher.class,
            EventEnvelopeValidator.class,
            JpaAuditingConfig.class,
            QueryDslConfig.class
    })
    static class TestConfig {

        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return new PostgreSQLContainer<>("postgres:15-alpine");
        }

        @Bean
        @ServiceConnection
        RabbitMQContainer rabbit() {
            return new RabbitMQContainer("rabbitmq:4.2.6-management");
        }

        @Bean
        @ServiceConnection(name = "redis")
        org.testcontainers.containers.GenericContainer<?> redis() {
            return new org.testcontainers.containers.GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
        }

        @Bean
        StubLookupClient stubLookupClient() {
            return new StubLookupClient();
        }
    }

    @Autowired
    private PostingAnalysisAttemptService attemptService;
    @Autowired
    private PostingAnalysisPublishHelper publishHelper;
    @Autowired
    private PostingAnalysisReconciliationService reconciliationService;
    @Autowired
    private InterviewReadinessService readinessService;
    @Autowired
    private StubLookupClient lookupClient;
    @Autowired
    private ApplicantRepository applicants;
    @Autowired
    private ApplicantJobPostingRepository postings;
    @Autowired
    private PostingJdAnalysisRepository jdAnalyses;
    @Autowired
    private PostingDocumentSubmissionRepository submissions;
    @Autowired
    private PostingDocumentAnalysisRepository documentAnalyses;
    @Autowired
    private PostingAnalysisAttemptRepository attempts;
    @Autowired
    private DomainEventPublisher domainEventPublisher;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PostingDocumentAnalysisResultService documentResultService;
    @Autowired
    private RabbitTemplate rabbit;
    @Autowired
    private RabbitMqProperties rabbitProperties;
    @Autowired
    private ObjectMapper objectMapper;

    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        lookupClient.reset();
        drainQueue(rabbitProperties.aiQueue());
    }

    // ===================== 1. JD 실패 후 동일 입력 재시도 =====================

    @Test
    @DisplayName("1. JD 실패 후 동일 입력 재시도가 INSUFFICIENT면 실패로 두고 잠금을 풀며, 다시 재시도해 OK면 JD 1회 성공으로 인정되고 공고가 잠긴다")
    void jdFailureThenSameInputRetryRejectsInsufficientAndAcceptsOk() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        OffsetDateTime t0 = OffsetDateTime.now();
        String j1 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            assertThat(attemptService.evaluateEligibility(locked, t0).decision())
                    .isEqualTo(PostingAnalysisActionDecision.START_JD);
            PostingAnalysisAttempt opened = attemptService.openJdAttempt(locked, null, j1, t0).orElseThrow();
            assertThat(opened.getDeadlineAt()).isEqualTo(t0.plusMinutes(5));
        });

        // when: AI가 JD 실패 회신
        sendJdFailure(owner, posting, 1, j1, "FETCH", "UPSTREAM_503");
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attempts.findByEventId(j1).orElseThrow().isFailed());

        // then: JD 실패 확정 → 재시도 가능, 공고·서류 편집 가능, #260 조회 정합성 일치
        PostingAnalysisEligibility afterFailure = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(1));
        assertThat(afterFailure.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(afterFailure.postingLocked()).isFalse();
        assertThat(afterFailure.documentLocked()).isFalse();
        assertThat(afterFailure.lastFailureCause()).isEqualTo(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE);
        InterviewReadiness failedReadiness = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(failedReadiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.JD_FAILED);
        assertThat(failedReadiness.retryable()).isTrue();
        assertThat(failedReadiness.available()).isFalse();

        // when: 동일 입력(jdVersion=1)으로 새 eventId(J2) 재시도했으나 INSUFFICIENT 회신
        String j2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            PostingAnalysisAttempt retried = attemptService.openJdAttempt(locked, null, j2, t0.plusMinutes(2)).orElseThrow();
            assertThat(retried.getEventId()).isEqualTo(j2);
            assertThat(retried.getJdVersion()).isEqualTo(1);
        });
        sendJdSuccess(owner, posting, 1, j2, JdStatus.INSUFFICIENT);
        await().atMost(Duration.ofSeconds(10)).until(() -> !attempts.findByEventId(j2).orElseThrow().isRequested());

        // then: 최초 성공이 아니고 공고·서류 잠금이 풀린다
        assertThat(attempts.findByEventId(j2).orElseThrow().isFailed()).isTrue();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).isEmpty();
        PostingAnalysisEligibility afterInsufficient = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(3));
        assertThat(afterInsufficient.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(afterInsufficient.postingLocked()).isFalse();
        assertThat(afterInsufficient.documentLocked()).isFalse();
        assertThat(afterInsufficient.lastFailureCause()).isEqualTo(PostingAnalysisFailureCause.RESULT_REJECTED);
        assertThat(afterInsufficient.lastErrorCode()).isEqualTo("JD_CONTENT_INSUFFICIENT");

        // when: 고치지 않은 동일 입력을 새 eventId(J3)로 다시 재시도해 OK 성공
        String j3 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openJdAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), null, j3, t0.plusMinutes(4))
                .orElseThrow());
        sendJdSuccess(owner, posting, 1, j3, JdStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD).isPresent());

        // then: 최초 입력 행 eventId(J1)는 보존되고 최초 성공 요청 ID는 J3, 공고 잠금·서류 편집 가능
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(posting.getJobPostingId(), 1).orElseThrow().getEventId())
                .isEqualTo(j1);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(j3);
        assertThat(attempts.findAllByPostingIdAndStageOrderByAttemptIdAsc(posting.getJobPostingId(), Stage.JD)).hasSize(3);

        PostingAnalysisEligibility afterJdSuccess = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(5));
        assertThat(afterJdSuccess.decision()).isEqualTo(PostingAnalysisActionDecision.START_DOCUMENT);
        assertThat(afterJdSuccess.postingLocked()).isTrue();
        assertThat(afterJdSuccess.documentLocked()).isFalse();
        assertThat(afterJdSuccess.reusesAcceptedJd()).isTrue();
        assertThat(afterJdSuccess.acceptedJd().eventId()).isEqualTo(j3);
        assertThat(afterJdSuccess.acceptedJd().jdStatus()).isEqualTo(JdStatus.OK);
    }

    // ===================== 2. JD 성공 후 서류만 재시도 (동일 입력 + 직무/PDF 보완) =====================

    @Test
    @DisplayName("2-a. JD 성공 후 서류만 실패하면 기존 JD를 재사용해 동일 서류를 새 요청 ID로 재시도해 성공한다")
    void documentFailureReusesJdAndRetriesSameSubmission() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        String j1 = createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/v1.pdf");
        OffsetDateTime t0 = OffsetDateTime.now();
        String d1 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, t0).orElseThrow();
        });
        sendDocumentFailure(owner, posting, 1, 1, d1, "DOCUMENT_ANALYSIS", "LLM_TIMEOUT", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        // when: 동일 제출본(v1)으로 새 요청 ID(D2) 재시도
        PostingAnalysisEligibility eligibility = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(1));
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);
        assertThat(eligibility.postingLocked()).isTrue();
        assertThat(eligibility.documentLocked()).isFalse();
        assertThat(eligibility.acceptedJd().eventId()).isEqualTo(j1);

        String d2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            PostingAnalysisAttempt retry = attemptService.openDocumentAttempt(locked, sub1, d2, t0.plusMinutes(2)).orElseThrow();
            assertThat(retry.getEventId()).isEqualTo(d2);
            assertThat(retry.getSubmissionVersion()).isEqualTo(1);
        });
        sendDocumentSuccess(owner, posting, 1, 1, d2, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT).isPresent());

        // then
        assertThat(attempts.findAllByPostingIdAndStageOrderByAttemptIdAsc(posting.getJobPostingId(), Stage.JD)).hasSize(1);
        assertThat(attempts.findAllByPostingIdAndStageOrderByAttemptIdAsc(posting.getJobPostingId(), Stage.DOCUMENT)).hasSize(2);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(j1);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT)).contains(d2);
        InterviewReadiness readiness = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(readiness.available()).isTrue();
        assertThat(readiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.COMPLETED);
    }

    @Test
    @DisplayName("2-b. JD 성공 후 직무 누락·PDF 오류로 실패하면 공고 잠금을 유지한 채 서류 보완·PDF 교체 후 서류만 재시도해 성공한다")
    void jobRoleUnresolvedAndPdfErrorRecoverByDocumentOnlyRetry() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        String j1 = createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/corrupted.pdf");
        OffsetDateTime t0 = OffsetDateTime.now();
        String d1 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, t0).orElseThrow();
        });

        // when 1: PDF 분석 불가(AI가 SUCCEEDED로 보냈지만 서버 수락 거절)
        sendDocumentSuccess(owner, posting, 1, 1, d1, JdStatus.INSUFFICIENT, "DEVELOPER", "BACKEND",
                "unavailable", "PDF_CORRUPTED");
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        InterviewReadiness pdfFailed = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(pdfFailed.guidance()).isEqualTo(PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED);
        assertThat(pdfFailed.retryable()).isTrue();
        assertThat(pdfFailed.available()).isFalse();

        // when 2: PDF 교체 후 새 제출본 v2로 서류만 재시도 → 이번엔 직무 추론 누락(JOB_ROLE_UNRESOLVED)
        PostingDocumentSubmission sub2 = createSubmission(posting, 2, "portfolios/fixed.pdf");
        String d2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub2, d2, t0.plusMinutes(1)).orElseThrow();
        });
        sendDocumentSuccess(owner, posting, 1, 2, d2, JdStatus.INSUFFICIENT, null, null, "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d2).orElseThrow().isFailed());

        PostingAnalysisEligibility unresolvedEligibility = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(2));
        assertThat(unresolvedEligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);
        assertThat(unresolvedEligibility.postingLocked()).isTrue();
        assertThat(unresolvedEligibility.documentLocked()).isFalse();
        assertThat(unresolvedEligibility.lastFailureCause()).isEqualTo(PostingAnalysisFailureCause.RESULT_REJECTED);
        assertThat(unresolvedEligibility.lastErrorCode()).isEqualTo("JOB_ROLE_UNRESOLVED");

        // when 3: 서류 보완(v3) 후 서류만 재시도해 직군·직무 확보
        PostingDocumentSubmission sub3 = createSubmission(posting, 3, "portfolios/fixed.pdf");
        String d3 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub3, d3, t0.plusMinutes(3)).orElseThrow();
        });
        sendDocumentSuccess(owner, posting, 1, 3, d3, JdStatus.INSUFFICIENT, "DEVELOPER", "BACKEND", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT).isPresent());

        // then: 기존 제출본 v1의 PDF 참조도 보존되고, JD는 1회 성공(J1) 재사용, 서류는 D3가 최초 성공
        assertThat(submissions.existsByJobPosting_JobPostingIdAndPortfolioFileKey(
                posting.getJobPostingId(), "portfolios/corrupted.pdf")).isTrue();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(j1);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT)).contains(d3);
        assertThat(readinessService.evaluate(owner.getPublicId(), posting.getPublicId()).available()).isTrue();
    }

    // ===================== 3. 성공한 단계의 중복 실행 차단 =====================

    @Test
    @DisplayName("3. 이미 성공한 JD·서류 단계는 새 시도를 열거나 재시도할 수 없고 공고·서류 모두 잠긴다")
    void blocksDuplicateExecutionOfSucceededStages() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        String d1 = UUID.randomUUID().toString();
        OffsetDateTime t0 = OffsetDateTime.now();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            // JD 이미 성공 → openJdAttempt·retryFailed 차단
            assertThat(attemptService.openJdAttempt(locked, sub1, UUID.randomUUID().toString(), t0)).isEmpty();
            assertThat(attemptService.retryFailed(posting.getPublicId(), owner.getApplicantId(),
                    Stage.JD, UUID.randomUUID().toString(), t0)).isEmpty();
            attemptService.openDocumentAttempt(locked, sub1, d1, t0).orElseThrow();
            // 서류 진행 중 → 중복 시도 차단
            assertThat(attemptService.openDocumentAttempt(locked, sub1, UUID.randomUUID().toString(), t0)).isEmpty();
        });

        sendDocumentSuccess(owner, posting, 1, 1, d1, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT).isPresent());

        // when / then: 서류 성공 후 동일 입력·새 제출본 모두 차단
        PostingDocumentSubmission sub2 = createSubmission(posting, 2, "portfolios/b.pdf");
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            PostingAnalysisEligibility completed = attemptService.evaluateEligibility(locked, t0.plusMinutes(1));
            assertThat(completed.decision()).isEqualTo(PostingAnalysisActionDecision.BLOCKED_ALREADY_COMPLETED);
            assertThat(completed.postingLocked()).isTrue();
            assertThat(completed.documentLocked()).isTrue();
            assertThat(attemptService.openDocumentAttempt(locked, sub1, UUID.randomUUID().toString(), t0)).isEmpty();
            assertThat(attemptService.openDocumentAttempt(locked, sub2, UUID.randomUUID().toString(), t0)).isEmpty();
            assertThat(attemptService.retryFailed(posting.getPublicId(), owner.getApplicantId(),
                    Stage.DOCUMENT, UUID.randomUUID().toString(), t0)).isEmpty();
        });
    }

    // ===================== 4. 동시 재시도 =====================

    @Test
    @DisplayName("4. JD·서류 실패 상태에서 동시에 재시도해도 공고 행 잠금으로 정확히 1건만 열린다")
    void serializesConcurrentRetriesForBothStages() throws Exception {
        // given: JD 실패
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        OffsetDateTime t0 = OffsetDateTime.now();
        String j1 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, j1, t0).orElseThrow();
        });
        sendJdFailure(owner, posting, 1, j1, "JD", "ERROR");
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(j1).orElseThrow().isFailed());

        // when: JD 동시 재시도
        ConcurrentLinkedQueue<String> jdWinners = new ConcurrentLinkedQueue<>();
        Runnable retryJd = () -> tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, UUID.randomUUID().toString(), OffsetDateTime.now())
                    .ifPresent(a -> jdWinners.add(a.getEventId()));
        });
        runConcurrently(retryJd, retryJd);

        // then
        assertThat(jdWinners).hasSize(1);
        sendJdSuccess(owner, posting, 1, jdWinners.element(), JdStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD).isPresent());

        // given: 서류 실패
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        String d1 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, OffsetDateTime.now()).orElseThrow();
        });
        sendDocumentFailure(owner, posting, 1, 1, d1, "ANALYZE", "ERROR", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        // when: 서류 동시 재시도
        ConcurrentLinkedQueue<String> docWinners = new ConcurrentLinkedQueue<>();
        Runnable retryDoc = () -> tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, UUID.randomUUID().toString(), OffsetDateTime.now())
                    .ifPresent(a -> docWinners.add(a.getEventId()));
        });
        runConcurrently(retryDoc, retryDoc);

        // then
        assertThat(docWinners).hasSize(1);
        assertThat(attempts.findAllByPostingIdAndStageOrderByAttemptIdAsc(posting.getJobPostingId(), Stage.DOCUMENT))
                .hasSize(2);
    }

    // ===================== 5 & 6. 이전 요청의 늦은 성공/실패 + 중복/역순 회신 =====================

    @Test
    @DisplayName("5·6. 이전 실패 시도의 늦은 성공·실패 회신과 중복·역순 회신은 새 시도와 최초 성공에 영향을 주지 않는다")
    void ignoresLateDuplicateAndReversedRepliesForBothStages() {
        // given: JD 실패(J1) → 재시도(J2)
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        String j1 = UUID.randomUUID().toString();
        String j2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, j1, OffsetDateTime.now()).orElseThrow();
        });
        sendJdFailure(owner, posting, 1, j1, "FETCH", "TIMEOUT");
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(j1).orElseThrow().isFailed());

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, j2, OffsetDateTime.now()).orElseThrow();
        });

        // when: 이전 시도 J1의 늦은 성공·실패 회신 발송 → J2는 여전히 REQUESTED
        sendJdSuccess(owner, posting, 1, j1, JdStatus.OK);
        sendJdFailure(owner, posting, 1, j1, "FETCH", "LATE_ERROR");
        awaitBrokerProcessed();
        assertThat(attempts.findByEventId(j2).orElseThrow().isRequested()).isTrue();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).isEmpty();

        // when: J2 성공 + 중복 성공 + 역순 실패
        sendJdSuccess(owner, posting, 1, j2, JdStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD).isPresent());
        OffsetDateTime jdFinishedAt = attempts.findByEventId(j2).orElseThrow().getFinishedAt();
        sendJdSuccess(owner, posting, 1, j2, JdStatus.INSUFFICIENT);
        sendJdFailure(owner, posting, 1, j2, "JD", "REVERSED_FAIL");
        awaitBrokerProcessed();
        assertThat(attempts.findByEventId(j2).orElseThrow().getFinishedAt()).isEqualTo(jdFinishedAt);
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(posting.getJobPostingId(), 1).orElseThrow().getJdStatus())
                .isEqualTo(JdStatus.OK);

        // given: 서류 실패(D1) → 재시도(D2)
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        String d1 = UUID.randomUUID().toString();
        String d2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, OffsetDateTime.now()).orElseThrow();
        });
        sendDocumentFailure(owner, posting, 1, 1, d1, "ANALYZE", "FAIL_1", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d2, OffsetDateTime.now()).orElseThrow();
        });

        // when: D1의 늦은 성공·실패 회신 → D2에 영향 없음
        sendDocumentSuccess(owner, posting, 1, 1, d1, JdStatus.OK, "기획", "PM", "pdf", null);
        sendDocumentFailure(owner, posting, 1, 1, d1, "ANALYZE", "LATE_FAIL", "pdf", null);
        awaitBrokerProcessed();
        assertThat(attempts.findByEventId(d2).orElseThrow().isRequested()).isTrue();

        // when: D2 성공 + 중복 성공 + 역순 실패 + D1 추가 늦은 성공
        sendDocumentSuccess(owner, posting, 1, 1, d2, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT).isPresent());
        OffsetDateTime docFinishedAt = attempts.findByEventId(d2).orElseThrow().getFinishedAt();

        sendDocumentSuccess(owner, posting, 1, 1, d2, JdStatus.OK, "DESIGN", "UX", "pdf", null);
        sendDocumentFailure(owner, posting, 1, 1, d2, "ANALYZE", "REVERSED_FAIL", "unavailable", null);
        sendDocumentSuccess(owner, posting, 1, 1, d1, JdStatus.OK, "DESIGN", "UX", "pdf", null);
        awaitBrokerProcessed();

        // then: 최초 성공(D2, DEVELOPER/BACKEND) 완전 불변
        PostingAnalysisAttempt accepted = attempts.findByEventId(d2).orElseThrow();
        assertThat(accepted.isAcceptedSuccess()).isTrue();
        assertThat(accepted.getFinishedAt()).isEqualTo(docFinishedAt);
        InterviewReadiness readiness = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(readiness.job()).isEqualTo("DEVELOPER");
        assertThat(readiness.role()).isEqualTo("BACKEND");
    }

    // ===================== 7. 발행 실패 및 상태 전환 롤백 =====================

    @Test
    @DisplayName("7-a. 커밋 전 트랜잭션 롤백 시 재시도 상태 전환도 롤백되고 RabbitMQ에는 0건 발행된다")
    void rollbackRevertsStateTransitionAndPublishesNothing() {
        // given: 서류 1차 실패
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        String d1 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, OffsetDateTime.now()).orElseThrow();
        });
        sendDocumentFailure(owner, posting, 1, 1, d1, "ANALYZE", "ORIG_ERR", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        // when: 재시도 후 롤백
        String rolledBackId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, rolledBackId, OffsetDateTime.now()).orElseThrow();
            publishHelper.publishAfterCommit(EventEnvelope.request(
                    EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED,
                    new PostingDocumentAnalysisRequestedData(owner.getApplicantId(), posting.getPublicId(),
                            1, 1, List.of(), List.of(), List.of(), List.of(), List.of(), null),
                    rolledBackId));
            status.setRollbackOnly();
        });

        // then: 원래 FAILED 상태·오류 유지, 새 시도 없음, AI 큐 발행 0건
        assertThat(attempts.findByEventId(rolledBackId)).isEmpty();
        PostingDocumentAnalysis kept = documentAnalyses
                .findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(posting.getJobPostingId(), 1, 1)
                .orElseThrow();
        assertThat(kept.isFailed()).isTrue();
        assertThat(kept.getErrorCode()).isEqualTo("ORIG_ERR");
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 400)).isNull();
    }

    @Test
    @DisplayName("7-b. 커밋 후 발행 실패(동기 예외·브로커 NACK)는 EVENT_PUBLISH 실패로 보상 전환해 무한 잠금을 막고, 이미 성공한 시도는 덮지 않는다")
    void publishFailureMarksFailedAndAllowsImmediateRetry() {
        // given: 브로커 전송 예외를 재현하는 헬퍼
        DomainEventPublisher failingPublisher = new DomainEventPublisher(null, rabbitProperties) {
            @Override
            public void publish(EventEnvelope<?> envelope,
                                java.util.function.Consumer<PublishFailure> onConfirmedFailure) {
                onConfirmedFailure.accept(new PublishFailure(
                        envelope.eventId(), PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE, "AmqpConnectException"));
                throw new AmqpConnectException(new ConnectException("broker down"));
            }
        };
        PostingAnalysisPublishHelper failingHelper = new PostingAnalysisPublishHelper(failingPublisher, attemptService);

        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        String j1 = UUID.randomUUID().toString();

        // when: 커밋은 성공했지만 afterCommit에서 브로커 전송 실패
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, j1, OffsetDateTime.now()).orElseThrow();
            failingHelper.publishAfterCommit(EventEnvelope.request(
                    EventType.POSTING_JD_ANALYSIS_REQUESTED,
                    new PostingJdAnalysisRequestedData(owner.getApplicantId(), posting.getPublicId(), "회사", "직무", "본문"),
                    j1));
        });

        // then: EVENT_PUBLISH / BROKER_SEND_FAILED로 확정 실패 → 무한 잠금 해제, 즉시 재시도 가능
        failingHelper.close();
        PostingAnalysisAttempt failedJd = attempts.findByEventId(j1).orElseThrow();
        assertThat(failedJd.isFailed()).isTrue();
        assertThat(failedJd.failureCause()).contains(PostingAnalysisFailureCause.PUBLISH_FAILED);
        assertThat(failedJd.getErrorCode()).isEqualTo(PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE);
        PostingAnalysisEligibility eligibility = evaluateLocked(posting.getJobPostingId(), OffsetDateTime.now());
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(eligibility.postingLocked()).isFalse();
        assertThat(readinessService.evaluate(owner.getPublicId(), posting.getPublicId()).retryable()).isTrue();

        // when: 재시도 J2는 정상 발행·성공 → 이어서 서류 D1 브로커 NACK 보상 검증
        String j2 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, j2, OffsetDateTime.now()).orElseThrow();
        });
        sendJdSuccess(owner, posting, 1, j2, JdStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD).isPresent());

        // 이미 성공한 J2에 늦게 markPublishFailed가 와도 덮어쓰지 않음
        assertThat(attemptService.markPublishFailed(j2, PostingAnalysisAttempt.BROKER_NACKED_CODE))
                .isEqualTo(PublishFailureResult.ALREADY_FINISHED);
        assertThat(attempts.findByEventId(j2).orElseThrow().isAcceptedSuccess()).isTrue();

        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        String d1 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, sub1, d1, OffsetDateTime.now()).orElseThrow();
        });
        assertThat(attemptService.markPublishFailed(d1, PostingAnalysisAttempt.BROKER_NACKED_CODE))
                .isEqualTo(PublishFailureResult.MARKED_FAILED);
        PostingAnalysisAttempt nackedDoc = attempts.findByEventId(d1).orElseThrow();
        assertThat(nackedDoc.failureCause()).contains(PostingAnalysisFailureCause.PUBLISH_FAILED);
        assertThat(nackedDoc.getErrorCode()).isEqualTo(PostingAnalysisAttempt.BROKER_NACKED_CODE);
        assertThat(readinessService.evaluate(owner.getPublicId(), posting.getPublicId()).analysisStatus())
                .isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_FAILED);
    }

    // ===================== 8. 응답 지연과 완료 이벤트 경합 =====================

    @Test
    @DisplayName("8. 단계별 지연 기준 초과 감지와 대조 중 실제 완료 이벤트 경합 시 먼저 도착한 완료 결과를 보존한다")
    void responseDelayDetectionAndCompletionRacePreservesLiveCompletion() throws Exception {
        // given: JD 기준 5m, 서류 기준 10m
        Applicant owner = newApplicant();
        ApplicantJobPosting postingA = newPosting(owner);
        ApplicantJobPosting postingB = newPosting(owner);
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(12);

        String jdDelayedId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(postingA.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, jdDelayedId, t0.plusMinutes(6)).orElseThrow();
        });
        createAcceptedJd(postingB, JdStatus.OK);
        PostingDocumentSubmission subB = createSubmission(postingB, 1, "portfolios/b.pdf");
        String docDelayedId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(postingB.getJobPostingId()).orElseThrow();
            attemptService.openDocumentAttempt(locked, subB, docDelayedId, t0).orElseThrow();
        });

        // then: t0 + 12m 기준 JD(경과 6m >= 5m)와 서류(경과 12m >= 10m) 모두 지연 감지되지만 실패 확정되지 않음
        OffsetDateTime now = t0.plusMinutes(12);
        List<DelayedAttemptSnapshot> delayedJd = attemptService.findDelayedAttempts(Stage.JD, now);
        List<DelayedAttemptSnapshot> delayedDoc = attemptService.findDelayedAttempts(Stage.DOCUMENT, now);
        assertThat(delayedJd).extracting(DelayedAttemptSnapshot::eventId).contains(jdDelayedId);
        assertThat(delayedDoc).extracting(DelayedAttemptSnapshot::eventId).contains(docDelayedId);
        // t0 + 8m 기준에서는 서류(경과 8m < 10m)는 지연 아님
        assertThat(attemptService.findDelayedAttempts(Stage.DOCUMENT, t0.plusMinutes(8)))
                .extracting(DelayedAttemptSnapshot::eventId).doesNotContain(docDelayedId);

        PostingAnalysisEligibility delayedEligibility = evaluateLocked(postingB.getJobPostingId(), now);
        assertThat(delayedEligibility.decision()).isEqualTo(PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED);
        assertThat(delayedEligibility.delayStatus()).isEqualTo(PostingAnalysisDelayStatus.DELAYED);
        assertThat(delayedEligibility.postingLocked()).isTrue();
        assertThat(delayedEligibility.documentLocked()).isTrue();
        assertThat(readinessService.evaluate(owner.getPublicId(), postingB.getPublicId()).analysisStatus())
                .isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_ANALYZING);

        // when: 대조(Phase 2)가 진행 중인 동안 실제 RabbitMQ 완료 이벤트가 먼저 도착해 커밋(Phase 2가 DB 잠금을 잡지 않음을 증명)
        CountDownLatch inLookup = new CountDownLatch(1);
        CountDownLatch releaseLookup = new CountDownLatch(1);
        lookupClient.stub(req -> {
            inLookup.countDown();
            try {
                assertThat(releaseLookup.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
            return PostingAnalysisStatusCheckCompletedData.documentOutcome(
                    req.originalEventId(),
                    LookupStatus.FAILED,
                    new PostingDocumentAnalysisCompletedData(
                            owner.getApplicantId(), postingB.getPublicId(), 1, 1,
                            PostingDocumentAnalysisCompletedData.Outcome.FAILED,
                            new PostingDocumentAnalysisCompletedData.Failure("ANALYZE", "STALE_LOOKUP_FAIL"),
                            JdStatus.OK, null, null, "pdf", null));
        });

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<ReconciliationResult> future = pool.submit(() ->
                    reconciliationService.reconcileDelayedAttempt(docDelayedId, now));
            assertThat(inLookup.await(5, TimeUnit.SECONDS)).isTrue();

            // 대조 호출 중에 실제 성공 완료 이벤트 도착
            sendDocumentSuccess(owner, postingB, 1, 1, docDelayedId, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null);
            await().atMost(Duration.ofSeconds(10)).until(() ->
                    attemptService.acceptedEventId(postingB.getJobPostingId(), Stage.DOCUMENT).isPresent());

            releaseLookup.countDown();
            ReconciliationResult result = future.get(10, TimeUnit.SECONDS);

            // then: 대조 Phase 3은 잠금 재확인으로 ALREADY_RESOLVED를 반환하고 실제 완료 성공을 보존
            assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.ALREADY_RESOLVED);
            assertThat(attempts.findByEventId(docDelayedId).orElseThrow().isAcceptedSuccess()).isTrue();
            InterviewReadiness readiness = readinessService.evaluate(owner.getPublicId(), postingB.getPublicId());
            assertThat(readiness.available()).isTrue();
            assertThat(readiness.job()).isEqualTo("DEVELOPER");
            assertThat(readiness.role()).isEqualTo("BACKEND");
        }
    }

    // ===================== 9. AI 결과 재사용 및 대조 분기 시나리오 =====================

    @Test
    @DisplayName("9-a. 지연된 JD 시도가 AI에 이미 성공 저장돼 있으면 재분석 없이 재사용하고 지정 제출본의 서류 분석을 이어간다")
    void reusesExistingAiJdSuccessWithoutReanalysis() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(10);
        String j1 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, sub1, j1, t0).orElseThrow();
        });
        drainQueue(rabbitProperties.aiQueue());

        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.jdOutcome(
                req.originalEventId(),
                LookupStatus.SUCCEEDED,
                new PostingJdAnalysisCompletedData(
                        owner.getApplicantId(), posting.getPublicId(), 1,
                        PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                        "DEVELOPER", "BACKEND", null, List.of(), List.of(), List.of(), List.of())));

        // when
        ReconciliationResult result = reconciliationService.reconcileDelayedAttempt(j1, t0.plusMinutes(6));

        // then: JD 재분석 발행 0건, 기존 J1이 최초 성공으로 확정, 지정 제출본 v1의 서류 분석 1건만 발행
        assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.REUSED_AI_SUCCESS);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(j1);
        assertThat(attempts.findAllByPostingIdAndStageOrderByAttemptIdAsc(posting.getJobPostingId(), Stage.JD)).hasSize(1);

        Message nextMessage = rabbit.receive(rabbitProperties.aiQueue(), 3000);
        assertThat(nextMessage).isNotNull();
        JsonNode body = readTree(nextMessage.getBody());
        assertThat(body.path("event_type").asText()).isEqualTo(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED.name());
        assertThat(body.at("/data/submission_version").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("9-a-2. 대조로 회수한 JD 성공 결과가 INSUFFICIENT면 실패로 거절해 서류 분석 없이 잠금을 풀고 면접을 막는다")
    void rejectsInsufficientJdFromReconciliation() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(10);
        String j1 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openJdAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), sub1, j1, t0).orElseThrow());
        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.jdOutcome(
                req.originalEventId(), LookupStatus.SUCCEEDED,
                new PostingJdAnalysisCompletedData(
                        owner.getApplicantId(), posting.getPublicId(), 1,
                        PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.INSUFFICIENT,
                        null, null, null, List.of(), List.of(), List.of(), List.of())));

        // when
        ReconciliationResult result = reconciliationService.reconcileDelayedAttempt(j1, t0.plusMinutes(6));

        // then
        assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.REJECTED_AI_SUCCESS_AS_FAILED);
        PostingJdAnalysis jd = jdAnalyses.findByEventId(j1).orElseThrow();
        assertThat(jd.isFailed()).isTrue();
        assertThat(jd.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(jd.getErrorCode()).isEqualTo("JD_CONTENT_INSUFFICIENT");
        assertThat(attempts.findByEventId(j1).orElseThrow().isFailed()).isTrue();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).isEmpty();
        PostingAnalysisEligibility eligibility = evaluateLocked(posting.getJobPostingId(), t0.plusMinutes(7));
        assertThat(eligibility.postingLocked()).isFalse();
        assertThat(eligibility.documentLocked()).isFalse();
        InterviewReadiness readiness = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(readiness.available()).isFalse();
        assertThat(readiness.retryable()).isTrue();
        assertThat(readiness.guidance()).isEqualTo(PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT);
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 500)).isNull();
    }

    @Test
    @DisplayName("9-b. 지연된 서류 시도의 AI 결과 대조: 기존 성공 재사용, 진행 중 중복 차단, 실패 확정 재시도, 대조 실패 보류 및 유실 확정 복구")
    void reconcilesDocumentDelayAcrossAllLookupOutcomes() {
        // given
        Applicant owner = newApplicant();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(15);
        OffsetDateTime now = t0.plusMinutes(15);

        // (1) 기존 성공 결과 재사용 + 이어서 도착한 늦은 실패 회신 방어
        ApplicantJobPosting pSuccess = newPosting(owner);
        createAcceptedJd(pSuccess, JdStatus.OK);
        PostingDocumentSubmission subSuccess = createSubmission(pSuccess, 1, "portfolios/s.pdf");
        String dSuccess = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pSuccess.getJobPostingId()).orElseThrow(), subSuccess, dSuccess, t0).orElseThrow());

        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.documentOutcome(
                req.originalEventId(), LookupStatus.SUCCEEDED,
                new PostingDocumentAnalysisCompletedData(
                        owner.getApplicantId(), pSuccess.getPublicId(), 1, 1,
                        PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                        "DEVELOPER", "BACKEND", "pdf", null)));

        ReconciliationResult reused = reconciliationService.reconcileDelayedAttempt(dSuccess, now);
        assertThat(reused.outcome()).isEqualTo(ReconciliationOutcome.REUSED_AI_SUCCESS);
        assertThat(attemptService.acceptedEventId(pSuccess.getJobPostingId(), Stage.DOCUMENT)).contains(dSuccess);
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
        // 역경합: 대조로 성공 확정된 뒤 늦게 도착한 RabbitMQ 실패 회신 무시
        sendDocumentFailure(owner, pSuccess, 1, 1, dSuccess, "ANALYZE", "LATE_FAIL", "pdf", null);
        awaitBrokerProcessed();
        assertThat(readinessService.evaluate(owner.getPublicId(), pSuccess.getPublicId()).available()).isTrue();

        // (2) IN_PROGRESS → 상태·잠금 유지, 중복 요청 차단
        ApplicantJobPosting pInProgress = newPosting(owner);
        createAcceptedJd(pInProgress, JdStatus.OK);
        PostingDocumentSubmission subInProgress = createSubmission(pInProgress, 1, "portfolios/p.pdf");
        String dInProgress = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pInProgress.getJobPostingId()).orElseThrow(), subInProgress, dInProgress, t0).orElseThrow());

        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.inProgress(req.originalEventId(), req.stage()));
        assertThat(reconciliationService.reconcileDelayedAttempt(dInProgress, now).outcome())
                .isEqualTo(ReconciliationOutcome.STILL_IN_PROGRESS);
        assertThat(attempts.findByEventId(dInProgress).orElseThrow().isRequested()).isTrue();
        tx.executeWithoutResult(status -> assertThat(attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pInProgress.getJobPostingId()).orElseThrow(),
                subInProgress, UUID.randomUUID().toString(), now)).isEmpty());

        // (3) FAILED 확정 → FAILED 전환 및 사용자 재시도 허용
        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.documentOutcome(
                req.originalEventId(), LookupStatus.FAILED,
                new PostingDocumentAnalysisCompletedData(
                        owner.getApplicantId(), pInProgress.getPublicId(), 1, 1,
                        PostingDocumentAnalysisCompletedData.Outcome.FAILED,
                        new PostingDocumentAnalysisCompletedData.Failure("ANALYZE", "AI_CONFIRMED_FAIL"),
                        JdStatus.OK, null, null, "pdf", null)));
        assertThat(reconciliationService.reconcileDelayedAttempt(dInProgress, now).outcome())
                .isEqualTo(ReconciliationOutcome.CONFIRMED_FAILED);
        assertThat(evaluateLocked(pInProgress.getJobPostingId(), now).decision())
                .isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);

        // (4) 대조 자체 실패(예외) & NOT_FOUND 보수적 보류 → 임의 잠금 해제 금지 → 유실 확정 시에만 복구
        ApplicantJobPosting pUnavailable = newPosting(owner);
        createAcceptedJd(pUnavailable, JdStatus.OK);
        PostingDocumentSubmission subUnavailable = createSubmission(pUnavailable, 1, "portfolios/u.pdf");
        String dUnavailable = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pUnavailable.getJobPostingId()).orElseThrow(), subUnavailable, dUnavailable, t0).orElseThrow());

        lookupClient.stub(req -> {
            throw new IllegalStateException("ai lookup timeout");
        });
        assertThat(reconciliationService.reconcileDelayedAttempt(dUnavailable, now).outcome())
                .isEqualTo(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED);
        assertThat(attempts.findByEventId(dUnavailable).orElseThrow().isRequested()).isTrue();

        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.notFound(req.originalEventId(), req.stage()));
        assertThat(reconciliationService.reconcileDelayedAttempt(dUnavailable, now).outcome())
                .isEqualTo(ReconciliationOutcome.NOT_FOUND_DEFERRED);
        assertThat(attempts.findByEventId(dUnavailable).orElseThrow().isRequested()).isTrue();

        // 지연 기준 미만 시점에서는 유실 확정 강제 복구도 거부
        assertThat(reconciliationService.failConfirmedLostAttempt(dUnavailable, "OPS_CONFIRMED_LOST", t0.plusMinutes(2)).outcome())
                .isEqualTo(ReconciliationOutcome.SKIPPED_NOT_DELAYED);

        // 지연 기준 초과 후 운영 확인 유실 확정 복구 → RECONCILIATION_MISSING 실패, 재시도 허용
        assertThat(reconciliationService.failConfirmedLostAttempt(dUnavailable, "OPS_CONFIRMED_LOST", now).outcome())
                .isEqualTo(ReconciliationOutcome.CONFIRMED_LOST_FAILED);
        PostingAnalysisAttempt lostAttempt = attempts.findByEventId(dUnavailable).orElseThrow();
        assertThat(lostAttempt.failureCause()).contains(PostingAnalysisFailureCause.RECONCILIATION_MISSING);
        assertThat(evaluateLocked(pUnavailable.getJobPostingId(), now).decision())
                .isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);
    }

    @Test
    @DisplayName("9-c. 대조로 회수한 서류 AI 성공 결과라도 직군·직무 누락이면 #260 수락 기준으로 거절해 재시도를 허용한다")
    void reconciledDocumentSuccessStillAppliesAcceptanceValidation() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, null);
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(15);
        String d1 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), sub1, d1, t0).orElseThrow());

        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.documentOutcome(
                req.originalEventId(), LookupStatus.SUCCEEDED,
                new PostingDocumentAnalysisCompletedData(
                        owner.getApplicantId(), posting.getPublicId(), 1, 1,
                        PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.INSUFFICIENT,
                        null, "BACKEND", "none", null)));

        // when
        ReconciliationResult result = reconciliationService.reconcileDelayedAttempt(d1, t0.plusMinutes(15));

        // then
        assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.REJECTED_AI_SUCCESS_AS_FAILED);
        assertThat(attempts.findByEventId(d1).orElseThrow().failureCause())
                .contains(PostingAnalysisFailureCause.RESULT_REJECTED);
        InterviewReadiness readiness = readinessService.evaluate(owner.getPublicId(), posting.getPublicId());
        assertThat(readiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_FAILED);
        assertThat(readiness.guidance()).isEqualTo(PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED);
        assertThat(readiness.retryable()).isTrue();
    }

    // ===================== 10. 공고 간 격리 =====================

    @Test
    @DisplayName("10. 같은 사용자의 공고 A·B는 실패·발행 보상·지연 대조·재시도·잠금 상태가 서로 완전히 격리된다")
    void isolatesRecoveryAndRetryAcrossPostings() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting postingA = newPosting(owner);
        ApplicantJobPosting postingB = newPosting(owner);
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(15);
        String ja = UUID.randomUUID().toString();
        String jb = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            attemptService.openJdAttempt(postings.findByIdForUpdate(postingA.getJobPostingId()).orElseThrow(), null, ja, t0)
                    .orElseThrow();
            attemptService.openJdAttempt(postings.findByIdForUpdate(postingB.getJobPostingId()).orElseThrow(), null, jb, t0)
                    .orElseThrow();
        });

        // when: A는 발행 실패 보상, B는 정상 성공
        assertThat(attemptService.markPublishFailed(ja, PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE))
                .isEqualTo(PublishFailureResult.MARKED_FAILED);
        sendJdSuccess(owner, postingB, 1, jb, JdStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(postingB.getJobPostingId(), Stage.JD).isPresent());

        // then: A에서 B의 eventId 재사용 시 예외·롤백되고 B에 영향 없음
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> attemptService.openJdAttempt(
                postings.findByIdForUpdate(postingA.getJobPostingId()).orElseThrow(), null, jb, OffsetDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class);

        PostingAnalysisEligibility eligA = evaluateLocked(postingA.getJobPostingId(), OffsetDateTime.now());
        PostingAnalysisEligibility eligB = evaluateLocked(postingB.getJobPostingId(), OffsetDateTime.now());
        assertThat(eligA.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(eligA.postingLocked()).isFalse();
        assertThat(eligB.decision()).isEqualTo(PostingAnalysisActionDecision.START_DOCUMENT);
        assertThat(eligB.postingLocked()).isTrue();
        assertThat(eligB.acceptedJd().eventId()).isEqualTo(jb);
    }

    // ===================== 11. 셀프 리뷰 보강: 잠금 경합 1차 캐시 방어 · 레거시 과거 버전 · 재시도 발행 실패 =====================

    @Test
    @DisplayName("11-a. 공고 행 잠금 대기 중 실제 성공이 먼저 커밋돼도 markPublishFailed·applyReconciledResponse·failConfirmedLostAttempt는 낡은 1차 캐시로 덮어쓰지 않는다")
    void lockContentionReadsFreshCommittedSuccessWithoutStaleCache() throws Exception {
        // given: 공고 3건 준비 (각각 markPublishFailed, applyReconciledResponse, failConfirmedLostAttempt 경합용)
        Applicant owner = newApplicant();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(15);
        OffsetDateTime now = t0.plusMinutes(15);

        ApplicantJobPosting pPublish = newPosting(owner);
        createAcceptedJd(pPublish, JdStatus.OK);
        PostingDocumentSubmission sPublish = createSubmission(pPublish, 1, "portfolios/p1.pdf");
        String dPublish = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pPublish.getJobPostingId()).orElseThrow(), sPublish, dPublish, t0).orElseThrow());

        ApplicantJobPosting pReconcile = newPosting(owner);
        createAcceptedJd(pReconcile, JdStatus.OK);
        PostingDocumentSubmission sReconcile = createSubmission(pReconcile, 1, "portfolios/p2.pdf");
        String dReconcile = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pReconcile.getJobPostingId()).orElseThrow(), sReconcile, dReconcile, t0).orElseThrow());

        ApplicantJobPosting pLost = newPosting(owner);
        createAcceptedJd(pLost, JdStatus.OK);
        PostingDocumentSubmission sLost = createSubmission(pLost, 1, "portfolios/p3.pdf");
        String dLost = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(pLost.getJobPostingId()).orElseThrow(), sLost, dLost, t0).orElseThrow());

        // when 1: 완료 처리가 공고 잠금을 쥔 상태에서 markPublishFailed가 잠금 대기 후 진입
        PublishFailureResult pubResult = raceWhileHoldingPostingLock(
                pPublish.getJobPostingId(),
                locked -> documentResultService.applyLocked(locked, dPublish,
                        new PostingDocumentAnalysisCompletedData(owner.getApplicantId(), pPublish.getPublicId(), 1, 1,
                                PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                                "DEVELOPER", "BACKEND", "pdf", null),
                        now),
                () -> attemptService.markPublishFailed(dPublish, PostingAnalysisAttempt.BROKER_NACKED_CODE, now));

        // when 2: 완료 처리가 공고 잠금을 쥔 상태에서 applyReconciledResponse(FAILED)가 잠금 대기 후 진입
        ReconciliationResult recResult = raceWhileHoldingPostingLock(
                pReconcile.getJobPostingId(),
                locked -> documentResultService.applyLocked(locked, dReconcile,
                        new PostingDocumentAnalysisCompletedData(owner.getApplicantId(), pReconcile.getPublicId(), 1, 1,
                                PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                                "DEVELOPER", "BACKEND", "pdf", null),
                        now),
                () -> reconciliationService.applyReconciledResponse(
                        PostingAnalysisStatusCheckCompletedData.documentOutcome(dReconcile, LookupStatus.FAILED,
                                new PostingDocumentAnalysisCompletedData(owner.getApplicantId(), pReconcile.getPublicId(), 1, 1,
                                        PostingDocumentAnalysisCompletedData.Outcome.FAILED,
                                        new PostingDocumentAnalysisCompletedData.Failure("ANALYZE", "STALE"),
                                        JdStatus.OK, null, null, "pdf", null)),
                        now));

        // when 3: 완료 처리가 공고 잠금을 쥔 상태에서 failConfirmedLostAttempt가 잠금 대기 후 진입
        ReconciliationResult lostResult = raceWhileHoldingPostingLock(
                pLost.getJobPostingId(),
                locked -> documentResultService.applyLocked(locked, dLost,
                        new PostingDocumentAnalysisCompletedData(owner.getApplicantId(), pLost.getPublicId(), 1, 1,
                                PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, JdStatus.OK,
                                "DEVELOPER", "BACKEND", "pdf", null),
                        now),
                () -> reconciliationService.failConfirmedLostAttempt(dLost, "OPS_CONFIRMED_LOST", now));

        // then: 세 경합 모두 먼저 커밋된 최초 성공을 신선하게 읽고 덮어쓰지 않음
        assertThat(pubResult).isEqualTo(PublishFailureResult.ALREADY_FINISHED);
        assertThat(recResult.outcome()).isEqualTo(ReconciliationOutcome.ALREADY_RESOLVED);
        assertThat(lostResult.outcome()).isEqualTo(ReconciliationOutcome.ALREADY_RESOLVED);
        assertThat(attemptService.acceptedEventId(pPublish.getJobPostingId(), Stage.DOCUMENT)).contains(dPublish);
        assertThat(attemptService.acceptedEventId(pReconcile.getJobPostingId(), Stage.DOCUMENT)).contains(dReconcile);
        assertThat(attemptService.acceptedEventId(pLost.getJobPostingId(), Stage.DOCUMENT)).contains(dLost);
    }

    @Test
    @DisplayName("11-b. #265 도입 전 과거 버전에 남은 REQUESTED 행이 있어도 현재 버전 실패 재시도를 막지 않고 지연 조회·대조에서 제외한다")
    void supersededLegacyRequestedRowDoesNotBlockCurrentRetryOrPolluteDelayDetection() {
        // given: 과거 jdVersion=1이 REQUESTED로 남은 채 공고가 jdVersion=2로 수정되고 v2가 FAILED된 레거시 상태
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(20);
        String oldJ1 = UUID.randomUUID().toString();
        String curJ2 = UUID.randomUUID().toString();

        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            attemptService.openJdAttempt(locked, null, oldJ1, t0).orElseThrow();
            locked.update("테스트 회사", "백엔드 개발자", "수정된 공고 본문", null);
            PostingJdAnalysis jdV2 = jdAnalyses.saveAndFlush(new PostingJdAnalysis(locked, 2, curJ2, t0.plusMinutes(1)));
            PostingAnalysisAttempt attemptV2 = attempts.saveAndFlush(
                    PostingAnalysisAttempt.first(jdV2, null, t0.plusMinutes(6)));
            jdV2.fail("FETCH", "TIMEOUT", t0.plusMinutes(2));
            attemptV2.finishJd(false);
        });

        OffsetDateTime now = t0.plusMinutes(20);

        // then: 과거 v1은 지연 목록과 대조에서 제외되고, 현재 v2는 RETRY_JD 및 retryFailed 허용
        assertThat(attemptService.findDelayedAttempts(Stage.JD, now))
                .extracting(DelayedAttemptSnapshot::eventId)
                .doesNotContain(oldJ1);
        assertThat(reconciliationService.reconcileDelayedAttempt(oldJ1, now).outcome())
                .isEqualTo(ReconciliationOutcome.STALE_ATTEMPT);

        PostingAnalysisEligibility eligibility = evaluateLocked(posting.getJobPostingId(), now);
        assertThat(eligibility.decision()).isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        assertThat(eligibility.postingLocked()).isFalse();

        String retryJ3 = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            PostingAnalysisAttempt reopened = attemptService.retryFailed(
                    posting.getPublicId(), owner.getApplicantId(), Stage.JD, retryJ3, now).orElseThrow();
            assertThat(reopened.getJdVersion()).isEqualTo(2);
            assertThat(reopened.getEventId()).isEqualTo(retryJ3);
        });
    }

    @Test
    @DisplayName("11-c. 동일 입력에서 AI 실패(D1) → 재시도 발행 실패(D2) → 3차 재시도 성공(D3) 시 각 시도의 실패 원인이 독립 보존된다")
    void preservesDistinctFailureCausesAcrossMultipleSameInputRetries() {
        // given
        Applicant owner = newApplicant();
        ApplicantJobPosting posting = newPosting(owner);
        createAcceptedJd(posting, JdStatus.OK);
        PostingDocumentSubmission sub1 = createSubmission(posting, 1, "portfolios/a.pdf");
        OffsetDateTime t0 = OffsetDateTime.now();
        String d1 = UUID.randomUUID().toString();
        String d2 = UUID.randomUUID().toString();
        String d3 = UUID.randomUUID().toString();

        // 1차 시도: AI 명시적 실패
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), sub1, d1, t0).orElseThrow());
        sendDocumentFailure(owner, posting, 1, 1, d1, "ANALYZE", "LLM_TIMEOUT", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() -> attempts.findByEventId(d1).orElseThrow().isFailed());

        // 2차 재시도: 커밋 후 발행 실패 보상
        tx.executeWithoutResult(status -> attemptService.retryFailed(
                posting.getPublicId(), owner.getApplicantId(), Stage.DOCUMENT, d2, t0.plusSeconds(10)).orElseThrow());
        assertThat(attemptService.markPublishFailed(d2, PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE, t0.plusSeconds(11)))
                .isEqualTo(PublishFailureResult.MARKED_FAILED);

        // 3차 재시도: 성공
        tx.executeWithoutResult(status -> attemptService.retryFailed(
                posting.getPublicId(), owner.getApplicantId(), Stage.DOCUMENT, d3, t0.plusSeconds(20)).orElseThrow());
        sendDocumentSuccess(owner, posting, 1, 1, d3, JdStatus.OK, "DEVELOPER", "BACKEND", "pdf", null);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT).isPresent());

        // then: 3건 모두 독립 이력 보존 + 입력 행 eventId는 최초 D1 유지 + 최초 성공은 D3
        PostingAnalysisAttempt a1 = attempts.findByEventId(d1).orElseThrow();
        PostingAnalysisAttempt a2 = attempts.findByEventId(d2).orElseThrow();
        PostingAnalysisAttempt a3 = attempts.findByEventId(d3).orElseThrow();
        assertThat(a1.failureCause()).contains(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE);
        assertThat(a1.getErrorCode()).isEqualTo("LLM_TIMEOUT");
        assertThat(a2.failureCause()).contains(PostingAnalysisFailureCause.PUBLISH_FAILED);
        assertThat(a2.getErrorCode()).isEqualTo(PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE);
        assertThat(a3.isAcceptedSuccess()).isTrue();
        assertThat(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                posting.getJobPostingId(), 1, 1).orElseThrow().getEventId()).isEqualTo(d1);
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.DOCUMENT)).contains(d3);
    }

    private <T> T raceWhileHoldingPostingLock(
            Long postingId,
            java.util.function.Consumer<ApplicantJobPosting> whileLocked,
            Callable<T> contendingCall) throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<T> contender = tx.execute(status -> {
                ApplicantJobPosting locked = postings.findByIdForUpdate(postingId).orElseThrow();
                Future<T> submitted = pool.submit(contendingCall);
                // 상대 트랜잭션이 실제로 공고 행 잠금(FOR UPDATE) 대기 상태에 들어갈 때까지 기다린 뒤 완료를 커밋한다.
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select count(*) from pg_stat_activity
                        where datname = current_database() and wait_event_type = 'Lock'
                          and cardinality(pg_blocking_pids(pid)) > 0
                        """, Integer.class) >= 1);
                whileLocked.accept(locked);
                return submitted;
            });
            return contender.get(15, TimeUnit.SECONDS);
        }
    }

    // ===================== 보조 메서드 =====================

    private Applicant newApplicant() {
        return applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build());
    }

    private ApplicantJobPosting newPosting(Applicant owner) {
        return postings.save(ApplicantJobPosting.builder()
                .applicant(owner)
                .companyName("테스트 회사")
                .positionName("백엔드 개발자")
                .description("Java Spring 백엔드 개발")
                .build());
    }

    private String createAcceptedJd(ApplicantJobPosting posting, JdStatus jdStatus) {
        String eventId = UUID.randomUUID().toString();
        OffsetDateTime at = OffsetDateTime.now().minusMinutes(20);
        tx.executeWithoutResult(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            PostingJdAnalysis jd = jdAnalyses.save(new PostingJdAnalysis(locked, 1, eventId, at));
            PostingAnalysisAttempt attempt = attempts.save(PostingAnalysisAttempt.first(jd, null, at.plusMinutes(5)));
            jd.succeed(jdStatus, null, at.plusSeconds(10));
            attempt.finishJd(true);
        });
        return eventId;
    }

    private PostingDocumentSubmission createSubmission(ApplicantJobPosting posting, int version, String portfolioKey) {
        return tx.execute(status -> {
            ApplicantJobPosting locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            Map<String, Object> snapshot = new HashMap<>();
            snapshot.put("educations", List.of());
            snapshot.put("experiences", List.of());
            snapshot.put("certifications", List.of());
            snapshot.put("awards", List.of());
            snapshot.put("essay", List.of(Map.of("question", "질문", "answer", "답변-" + version)));
            snapshot.put("portfolio", portfolioKey == null ? null : Map.of(
                    "portfolio_public_id", UUID.randomUUID().toString(),
                    "file", Map.of("bucket", "test-bucket", "key", portfolioKey,
                            "file_name", "p.pdf", "file_size", 64)));
            return submissions.saveAndFlush(PostingDocumentSubmission.submit(
                    locked, version, snapshot, "hash-" + version + "-" + UUID.randomUUID().toString().substring(0, 8),
                    portfolioKey, OffsetDateTime.now()));
        });
    }

    private PostingAnalysisEligibility evaluateLocked(Long postingId, OffsetDateTime now) {
        return tx.execute(status -> attemptService.evaluateEligibility(
                postings.findByIdForUpdate(postingId).orElseThrow(), now));
    }

    private void sendJdSuccess(Applicant owner, ApplicantJobPosting posting, int jdVersion,
                               String correlationId, JdStatus jdStatus) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", owner.getApplicantId());
        data.put("posting_public_id", posting.getPublicId());
        data.put("jd_version", jdVersion);
        data.put("outcome", "SUCCEEDED");
        data.put("jd_status", jdStatus.name());
        if (jdStatus == JdStatus.OK) {
            data.put("job", "DEVELOPER");
            data.put("role", "BACKEND");
        }
        publishResult(EventType.POSTING_JD_ANALYSIS_COMPLETED, correlationId, data);
    }

    private void sendJdFailure(Applicant owner, ApplicantJobPosting posting, int jdVersion,
                               String correlationId, String stage, String code) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", owner.getApplicantId());
        data.put("posting_public_id", posting.getPublicId());
        data.put("jd_version", jdVersion);
        data.put("outcome", "FAILED");
        data.put("error", Map.of("stage", stage, "code", code));
        publishResult(EventType.POSTING_JD_ANALYSIS_COMPLETED, correlationId, data);
    }

    private void sendDocumentSuccess(Applicant owner, ApplicantJobPosting posting, int jdVersion, int submissionVersion,
                                     String correlationId, JdStatus jdStatus, String job, String role,
                                     String portfolioStatus, String portfolioIssue) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", owner.getApplicantId());
        data.put("posting_public_id", posting.getPublicId());
        data.put("jd_version", jdVersion);
        data.put("submission_version", submissionVersion);
        data.put("outcome", "SUCCEEDED");
        data.put("error", null);
        data.put("jd_status", jdStatus.name());
        data.put("job", job);
        data.put("role", role);
        data.put("portfolio_status", portfolioStatus);
        data.put("portfolio_issue", portfolioIssue);
        publishResult(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, correlationId, data);
    }

    private void sendDocumentFailure(Applicant owner, ApplicantJobPosting posting, int jdVersion, int submissionVersion,
                                     String correlationId, String errorStage, String errorCode,
                                     String portfolioStatus, String portfolioIssue) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", owner.getApplicantId());
        data.put("posting_public_id", posting.getPublicId());
        data.put("jd_version", jdVersion);
        data.put("submission_version", submissionVersion);
        data.put("outcome", "FAILED");
        data.put("error", Map.of("stage", errorStage, "code", errorCode));
        data.put("jd_status", JdStatus.OK.name());
        data.put("job", null);
        data.put("role", null);
        data.put("portfolio_status", portfolioStatus);
        data.put("portfolio_issue", portfolioIssue);
        publishResult(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, correlationId, data);
    }

    private void publishResult(EventType type, String correlationId, Map<String, Object> data) {
        var envelope = EventEnvelope.result(type, data, UUID.randomUUID().toString(), correlationId);
        rabbit.convertAndSend(rabbitProperties.domainExchange(), EventRoutingKeys.from(type), envelope);
    }

    /** 앞선 브로커 회신이 모두 소비될 때까지 마커 형식 오류 메시지를 DLQ에서 확인한다. */
    private void awaitBrokerProcessed() {
        String markerId = UUID.randomUUID().toString();
        var envelope = EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED,
                Map.of("applicant_id", "marker-not-a-number"), markerId, UUID.randomUUID().toString());
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED), envelope);
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            Message msg;
            while ((msg = rabbit.receive(rabbitProperties.springDlq(), 200)) != null) {
                if (markerId.equals(readTree(msg.getBody()).path("event_id").asText())) {
                    return true;
                }
            }
            return false;
        });
    }

    private void drainQueue(String queueName) {
        while (rabbit.receive(queueName, 50) != null) {
            // drain leftover test messages
        }
    }

    private JsonNode readTree(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void runConcurrently(Runnable first, Runnable second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Void> task1 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            first.run();
            return null;
        };
        Callable<Void> task2 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            second.run();
            return null;
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Void> f1 = pool.submit(task1);
            Future<Void> f2 = pool.submit(task2);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            f1.get(15, TimeUnit.SECONDS);
            f2.get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    void unroutableMandatoryMessageUnlocksRetry() {
        // 격리된 브로커의 amq.direct에는 공고 분석 라우팅 키로 바인딩한 큐가 없다.
        var unbound = new RabbitMqProperties("amq.direct", rabbitProperties.deadLetterExchange(),
                rabbitProperties.springQueue(), rabbitProperties.springDlq(),
                rabbitProperties.aiQueue(), rabbitProperties.aiDlq());
        var helper = new PostingAnalysisPublishHelper(new DomainEventPublisher(rabbit, unbound), attemptService);
        var owner = newApplicant();
        String id = delayedJd(owner);
        Long postingId = attempts.findByEventId(id).orElseThrow().getPostingId();
        var posting = postings.findById(postingId).orElseThrow();
        try {
            helper.publishNow(EventEnvelope.request(EventType.POSTING_JD_ANALYSIS_REQUESTED,
                    new PostingJdAnalysisRequestedData(owner.getApplicantId(), posting.getPublicId(), "회사", "직무", "본문"),
                    id));
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(attempts.findByEventId(id).orElseThrow().getErrorCode()).isEqualTo("BROKER_RETURNED"));
            assertThat(evaluateLocked(postingId, OffsetDateTime.now()).decision())
                    .isEqualTo(PostingAnalysisActionDecision.RETRY_JD);
        } finally {
            helper.close();
        }
    }

    private String delayedJd(Applicant owner) {
        var posting = newPosting(owner);
        String id = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.openJdAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(),
                null, id, OffsetDateTime.now().minusMinutes(20)).orElseThrow());
        return id;
    }

    @Test
    void rejectsLookupForDifferentActiveRequest() {
        String first = delayedJd(newApplicant());
        String second = delayedJd(newApplicant());
        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.inProgress(second, "JD"));
        var result = reconciliationService.reconcileDelayedAttempt(first, OffsetDateTime.now());
        assertThat(result.outcome()).isEqualTo(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED);
        assertThat(result.eventId()).isEqualTo(first);
        lookupClient.stub(req -> PostingAnalysisStatusCheckCompletedData.inProgress(first, "DOCUMENT"));
        assertThat(reconciliationService.reconcileDelayedAttempt(first, OffsetDateTime.now()).outcome())
                .isEqualTo(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED);
        assertThat(attempts.findByEventId(first).orElseThrow().isRequested()).isTrue();
        assertThat(attempts.findByEventId(second).orElseThrow().isRequested()).isTrue();
    }

    @Test
    void withdrawalDuringLookupPreventsRecovery() {
        Applicant owner = newApplicant();
        String id = delayedJd(owner);
        lookupClient.stub(req -> {
            tx.executeWithoutResult(status -> applicants.findById(owner.getApplicantId()).orElseThrow().withdraw());
            return PostingAnalysisStatusCheckCompletedData.inProgress(id, "JD");
        });
        assertThat(reconciliationService.reconcileDelayedAttempt(id, OffsetDateTime.now()).outcome())
                .isEqualTo(ReconciliationOutcome.SKIPPED_NOT_FOUND);
        lookupClient.stub(req -> { throw new AssertionError("탈퇴 후 대조 금지"); });
        assertThat(reconciliationService.reconcileDelayedAttempt(id, OffsetDateTime.now()).outcome())
                .isEqualTo(ReconciliationOutcome.SKIPPED_NOT_FOUND);
    }

    @Test
    void currentSuccessfulVersionSupportsDocumentsWithoutReplacingFirstSuccess() {
        var posting = newPosting(newApplicant());
        String original = createAcceptedJd(posting, JdStatus.OK);
        var submission = createSubmission(posting, 1, null);
        tx.executeWithoutResult(status -> {
            var locked = postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow();
            locked.update("회사", "새 직무", "수정 본문", null);
            var now = OffsetDateTime.now();
            var jd = jdAnalyses.save(new PostingJdAnalysis(locked, 2, UUID.randomUUID().toString(), now));
            jd.succeed(JdStatus.OK, null, now);
            var attempt = attemptService.openDocumentAttempt(locked, submission, UUID.randomUUID().toString(), now);
            assertThat(attempt.orElseThrow().getJdVersion()).isEqualTo(2);
            assertThat(attemptService.acceptedEventId(locked.getJobPostingId(), Stage.JD)).contains(original);
        });
    }

    @Test
    void legacyJdCanBeRecoveredDirectlyByOriginalId() {
        var posting = newPosting(newApplicant());
        String id = UUID.randomUUID().toString();
        jdAnalyses.save(new PostingJdAnalysis(posting, 1, id, OffsetDateTime.now().minusMinutes(20)));
        assertThat(reconciliationService.failConfirmedLostAttempt(id, null, OffsetDateTime.now()).outcome())
                .isEqualTo(ReconciliationOutcome.CONFIRMED_LOST_FAILED);
        assertThat(jdAnalyses.findByEventId(id).orElseThrow().isFailed()).isTrue();
    }

    @Test
    void delayedScanIncludesLegacyDocumentOnce() {
        var posting = newPosting(newApplicant());
        String jd = createAcceptedJd(posting, JdStatus.OK);
        var submission = createSubmission(posting, 1, null);
        String id = UUID.randomUUID().toString();
        documentAnalyses.save(PostingDocumentAnalysis.request(submission, jdAnalyses.findByEventId(jd).orElseThrow(),
                id, OffsetDateTime.now().minusMinutes(20)));
        assertThat(attemptService.findDelayedAttempts(Stage.DOCUMENT, OffsetDateTime.now()))
                .extracting(DelayedAttemptSnapshot::eventId).containsOnlyOnce(id);
        assertThat(reconciliationService.failConfirmedLostAttempt(id, null, OffsetDateTime.now()).outcome())
                .isEqualTo(ReconciliationOutcome.CONFIRMED_LOST_FAILED);
    }

    @Autowired
    private jakarta.persistence.EntityManagerFactory entityManagerFactory;

    @Test
    void delayedScanCommitsEachPostingBeforeWaitingOnNextLock() throws Exception {
        var first = newPosting(newApplicant());
        var second = newPosting(newApplicant());
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        var at = OffsetDateTime.now().minusMinutes(20);
        jdAnalyses.save(new PostingJdAnalysis(first, 1, firstId, at));
        jdAnalyses.save(new PostingJdAnalysis(second, 1, secondId, at));

        var delayed = raceWhileHoldingPostingLock(second.getJobPostingId(), locked -> {
            // 두 번째 공고가 잠금 대기 중이어도 첫 번째 복원은 다른 트랜잭션에서 읽을 수 있어야 한다.
            assertThat(attempts.findByEventId(firstId)).isPresent();
            assertThat(attempts.findByEventId(secondId)).isEmpty();
        }, () -> attemptService.findDelayedAttempts(Stage.JD, OffsetDateTime.now()));
        assertThat(delayed).extracting(DelayedAttemptSnapshot::eventId).containsOnlyOnce(firstId, secondId);
    }

    @Test
    void delayedScanFiltersWithdrawnOwnersWithoutLoadingApplicants() {
        var owner = newApplicant();
        String removed = delayedJd(owner);
        String active = delayedJd(newApplicant());
        tx.executeWithoutResult(status -> applicants.findById(owner.getApplicantId()).orElseThrow().withdraw());
        var now = OffsetDateTime.now();
        var statistics = entityManagerFactory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            var owners = statistics.getEntityStatistics(Applicant.class.getName());
            long before = owners.getLoadCount();
            assertThat(attemptService.findDelayedAttempts(Stage.JD, now))
                    .extracting(DelayedAttemptSnapshot::eventId).contains(active).doesNotContain(removed);
            assertThat(owners.getLoadCount()).isEqualTo(before);
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
        assertThat(attempts.findDelayedWithExplicitDeadline(Stage.JD, now))
                .extracting(PostingAnalysisAttempt::getEventId).contains(active).doesNotContain(removed);
        assertThat(attempts.findDelayedByDeadlineOrRequestedAt(Stage.JD, now, now.minusMinutes(5)))
                .extracting(PostingAnalysisAttempt::getEventId).contains(active).doesNotContain(removed);
    }

    @Autowired
    private PostingAnalysisCheckScheduler scheduler;

    @Test
    void delayedJdCheckRecoversOriginalAndStartsDocumentsOnce() {
        var owner = newApplicant();
        var posting = newPosting(owner);
        var submission = createSubmission(posting, 1, null);
        String original = UUID.randomUUID().toString();
        var at = OffsetDateTime.now().minusDays(2);
        tx.executeWithoutResult(status -> attemptService.openJdAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), submission, original, at)
                .orElseThrow());

        scheduler.scan(Stage.JD, at.plusMinutes(4));
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 200)).isNull();
        scheduler.scan(Stage.JD, at.plusMinutes(6));
        String check = readCheck(original, "JD", posting);
        scheduler.scan(Stage.JD, at.plusMinutes(7));
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 200)).isNull();

        Map<String, Object> response = Map.of("original_event_id", original, "stage", "JD", "status", "SUCCEEDED",
                "jd_result", Map.of("applicant_id", owner.getApplicantId(), "posting_public_id", posting.getPublicId(),
                        "jd_version", 1, "outcome", "SUCCEEDED", "jd_status", "OK", "job", "DEVELOPER", "role", "BACKEND"));
        publishResult(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, original, response);
        publishResult(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, check,
                Map.of("original_event_id", original, "stage", "JD", "status", "NOT_FOUND"));
        awaitBrokerProcessed();
        assertThat(attempts.findByEventId(original).orElseThrow().isRequested()).isTrue();

        publishResult(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, check, response);
        publishResult(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, check, response);
        awaitBrokerProcessed();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(original);
        Message document = rabbit.receive(rabbitProperties.aiQueue(), 3000);
        assertThat(document).isNotNull();
        assertThat(readTree(document.getBody()).path("event_type").asText())
                .isEqualTo("POSTING_DOCUMENT_ANALYSIS_REQUESTED");
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
    }

    @Test
    void delayedDocumentCheckConfirmsFailureWithoutRetryingAnalysis() {
        var owner = newApplicant();
        var posting = newPosting(owner);
        String jd = createAcceptedJd(posting, JdStatus.OK);
        var submission = createSubmission(posting, 1, null);
        String original = UUID.randomUUID().toString();
        var at = OffsetDateTime.now().minusDays(2);
        tx.executeWithoutResult(status -> attemptService.openDocumentAttempt(
                postings.findByIdForUpdate(posting.getJobPostingId()).orElseThrow(), submission, original, at)
                .orElseThrow());
        scheduler.scan(Stage.DOCUMENT, at.plusMinutes(11));
        String check = readCheck(original, "DOCUMENT", posting);
        publishResult(EventType.POSTING_ANALYSIS_STATUS_CHECK_COMPLETED, check,
                Map.of("original_event_id", original, "stage", "DOCUMENT", "status", "FAILED",
                        "document_result", Map.of("applicant_id", owner.getApplicantId(),
                                "posting_public_id", posting.getPublicId(), "jd_version", 1,
                                "submission_version", 1, "outcome", "FAILED",
                                "error", Map.of("stage", "ANALYZE", "code", "AI_CONFIRMED_FAIL"))));
        awaitBrokerProcessed();
        assertThat(attempts.findByEventId(original).orElseThrow().isFailed()).isTrue();
        assertThat(attemptService.acceptedEventId(posting.getJobPostingId(), Stage.JD)).contains(jd);
        assertThat(evaluateLocked(posting.getJobPostingId(), OffsetDateTime.now()).decision())
                .isEqualTo(PostingAnalysisActionDecision.RETRY_DOCUMENT);
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
    }

    @Autowired
    private PostingAnalysisCheckRepository checks;

    @Test
    void expiredLookupDoesNotAuthorizeLateReplyOrConsumeOriginalAnalysis() {
        String original = delayedJd(newApplicant());
        String oldCheck = UUID.randomUUID().toString();
        String currentCheck = UUID.randomUUID().toString();
        assertThat(checks.reserve("JD", original, oldCheck, Duration.ofMillis(200))).isTrue();
        await().atMost(Duration.ofSeconds(5)).until(() ->
                checks.reserve("JD", original, currentCheck, Duration.ofMinutes(1)));
        assertThat(checks.matches("JD", original, oldCheck)).isFalse();
        assertThat(checks.matches("DOCUMENT", original, currentCheck)).isFalse();
        assertThat(checks.matches("JD", original, currentCheck)).isTrue();
        assertThat(attempts.findByEventId(original).orElseThrow().isRequested()).isTrue();
    }

    private String readCheck(String original, String stage, ApplicantJobPosting posting) {
        Message message = rabbit.receive(rabbitProperties.aiQueue(), 3000);
        assertThat(message).isNotNull();
        assertThat(message.getMessageProperties().getReceivedRoutingKey())
                .isEqualTo("posting.analysis.status.check.requested");
        JsonNode body = readTree(message.getBody());
        assertThat(body.path("event_type").asText()).isEqualTo("POSTING_ANALYSIS_STATUS_CHECK_REQUESTED");
        assertThat(body.at("/data/original_event_id").asText()).isEqualTo(original);
        assertThat(body.at("/data/stage").asText()).isEqualTo(stage);
        assertThat(body.at("/data/posting_public_id").asText()).isEqualTo(posting.getPublicId());
        assertThat(body.at("/data/jd_version").asInt()).isEqualTo(1);
        assertThat(body.at("/data/submission_version").asInt()).isEqualTo(1);
        String check = body.path("event_id").asText();
        assertThat(check).isNotBlank().isNotEqualTo(original);
        return check;
    }
}
