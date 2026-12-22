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
import com.weiver.global.event.util.EventRoutingKeys;
import com.weiver.global.event.validation.EventEnvelopeValidator;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Failure;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Outcome;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import jakarta.persistence.EntityManager;
import org.hibernate.BaseSessionEventListener;
import org.hibernate.Session;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 실제 PostgreSQL 15·RabbitMQ 4.2 컨테이너로 공고별 서류 분석 완료 회신(#260)의 반영·거절·무시와,
 * 공고당 최초 성공 1회 기준의 면접 준비 판정을 검증한다.
 *
 * <p>회신은 실제 AI 서버가 아니라 테스트가 만든 <b>시험용 AI 응답</b>이다. 요청 행·제출본·JD 분석은 리포지토리로 직접 준비하고,
 * 브로커 경로 테스트는 완료 이벤트를 domain.events 익스체인지로 보내 실제 {@link DomainEventListener}가 받게 한다.
 */
@SpringBootTest(classes = PostingDocumentAnalysisResultIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.config.location=optional:classpath:/posting-document-analysis-result-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "spring.rabbitmq.publisher-confirm-type=correlated",
                "weiver.rabbitmq.domain-exchange=domain.events",
                "weiver.rabbitmq.dead-letter-exchange=domain.events.dlx",
                "weiver.rabbitmq.spring-queue=spring.domain.events.queue",
                "weiver.rabbitmq.spring-dlq=spring.domain.events.dlq",
                "weiver.rabbitmq.ai-queue=ai.domain.events.queue",
                "weiver.rabbitmq.ai-dlq=ai.domain.events.dlq"
        })
class PostingDocumentAnalysisResultIntegrationTest {

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties(RabbitMqProperties.class)
    @Import({PostingAnalysisAttemptService.class, PostingDocumentAnalysisResultService.class, PostingDocumentAnalysisCompletedHandler.class,
            InterviewReadinessService.class, ApplicantJobPostingService.class, PostingEditLockService.class, ApplicantProvider.class,
            RabbitTopologyConfig.class, RabbitMessageConfig.class,
            DomainEventListener.class, DomainEventDispatcher.class, EventEnvelopeValidator.class,
            JpaAuditingConfig.class, QueryDslConfig.class})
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
    }

    @Autowired
    private PostingAnalysisAttemptService attemptService;
    @Autowired
    private PostingAnalysisAttemptRepository attempts;
    @Autowired
    private PostingDocumentAnalysisResultService service;
    @Autowired
    private InterviewReadinessService readinessService;
    @Autowired
    private ApplicantRepository applicants;
    @Autowired
    private ApplicantJobPostingRepository postings;
    @Autowired
    private PostingJdAnalysisRepository jdAnalyses;
    @Autowired
    private PostingDocumentSubmissionRepository submissions;
    @Autowired
    private PostingDocumentAnalysisRepository analyses;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private RabbitTemplate rabbit;
    @Autowired
    private RabbitMqProperties rabbitProperties;
    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    // ===================== 서비스(실제 DB) =====================

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("거절된 회신의 직군과 직무는 재시도로 입력을 초기화해도 해당 시도에 남는다")
    void preservesRejectedReply(boolean legacy) {
        Seed seed = seed(owner());
        var tx = new TransactionTemplate(transactionManager);
        if (legacy) {
            tx.executeWithoutResult(status -> reload(seed).rejectSuccess("PORTFOLIO_NOT_ANALYZED",
                    "개발", "서버", "unavailable", "FILE_ERROR", OffsetDateTime.now()));
        } else {
            service.complete(seed.eventId(), success(seed, "개발", "서버", "unavailable", "FILE_ERROR"));
        }
        String next = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(),
                Stage.DOCUMENT, next, OffsetDateTime.now()).orElseThrow());
        assertThat(reload(seed).getJob()).isNull();
        service.complete(next, success(seed, "기획", "PM", "pdf", null));
        assertThat(attempts.findByEventId(seed.eventId()).orElseThrow())
                .extracting(PostingAnalysisAttempt::getJob, PostingAnalysisAttempt::getRole)
                .containsExactly("개발", "서버");
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.DOCUMENT)).contains(next);
    }

    @Test
    @DisplayName("컬럼 추가 전 거절된 재시도의 원문은 마지막 실패에만 보완한다")
    void restoresOnlyLastRejectedAttempt() {
        Seed seed = seed(owner());
        var tx = new TransactionTemplate(transactionManager);
        service.complete(seed.eventId(), failure(seed, "DOCUMENT_ANALYSIS", "INTERNAL"));
        String second = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(),
                Stage.DOCUMENT, second, OffsetDateTime.now()).orElseThrow());
        service.complete(second, success(seed, "개발", "서버", "unavailable", "FILE_ERROR"));
        jdbc.update("update posting_analysis_attempts set job = null, role = null where event_id = ?", second);
        tx.executeWithoutResult(status -> attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(),
                Stage.DOCUMENT, UUID.randomUUID().toString(), OffsetDateTime.now()).orElseThrow());
        assertThat(attempts.findByEventId(seed.eventId()).orElseThrow().getJob()).isNull();
        assertThat(attempts.findByEventId(second).orElseThrow())
                .extracting(PostingAnalysisAttempt::getJob, PostingAnalysisAttempt::getRole)
                .containsExactly("개발", "서버");
    }

    @Test
    @DisplayName("종료 시각이 앞선 미인정 JD 시도가 기존 최초 성공을 대체하지 않는다")
    void ignoresUnacceptedJdWhenClocksDiffer() {
        Seed seed = seed(owner());
        String original = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(seed.postingId(), 1)
                .orElseThrow().getEventId();
        String later = UUID.randomUUID().toString();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var posting = postings.findById(seed.postingId()).orElseThrow();
            posting.update("회사", "직무", "수정", null);
            var jd = jdAnalyses.save(new PostingJdAnalysis(posting, 2, later, OffsetDateTime.now()));
            var attempt = attempts.save(PostingAnalysisAttempt.first(jd, null));
            jd.succeed(JdStatus.OK, null);
            attempt.finishJd(false);
        });
        jdbc.update("update posting_jd_analyses set finished_at = finished_at - interval '1 day' where event_id = ?", later);
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.JD)).contains(original);
    }

    @Test
    @DisplayName("기존 성공과 최초 성공 시도는 한 SQL 문으로 같은 스냅샷에서 조회한다")
    void singleSnapshotForAcceptedId() {
        Seed seed = seed(owner());
        String original = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(seed.postingId(), 1)
                .orElseThrow().getEventId();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            AtomicInteger statements = new AtomicInteger();
            entityManager.unwrap(Session.class).addEventListeners(new BaseSessionEventListener() {
                @Override
                public void jdbcPrepareStatementStart() {
                    statements.incrementAndGet();
                }
            });
            assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.JD)).contains(original);
            assertThat(statements.getAndSet(0)).isOne();
            assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.DOCUMENT)).isEmpty();
            assertThat(statements.get()).isOne();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("이력이 없는 다른 공고의 JD 및 서류 요청 ID를 재시도에 사용할 수 없다")
    void rejectsLegacyEventCollision(boolean useJd) {
        Seed other = seed(owner());
        String id = useJd ? jdAnalyses.findByPosting_JobPostingIdAndJdVersion(other.postingId(), 1)
                .orElseThrow().getEventId() : other.eventId();
        Seed seed = seed(owner());
        service.complete(seed.eventId(), failure(seed, "DOCUMENT_ANALYSIS", "INTERNAL"));
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(), Stage.DOCUMENT,
                        id, OffsetDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(reload(seed).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(attempts.findByEventId(id)).isEmpty();
        service.complete(other.eventId(), success(other, "개발", "서버", "pdf", null));
        assertThat(readiness(other).available()).isTrue();
    }

    @Test
    @DisplayName("요청 ID 중복으로 재시도 저장이 실패하면 입력 상태도 함께 롤백한다")
    void duplicateEventRollsBackRetry() {
        Seed seed = seed(owner());
        service.complete(seed.eventId(), failure(seed, "DOCUMENT_ANALYSIS", "INTERNAL"));
        String retryId = UUID.randomUUID().toString();
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(),
                Stage.DOCUMENT, retryId, OffsetDateTime.now()).orElseThrow());
        service.complete(retryId, failure(seed, "DOCUMENT_ANALYSIS", "DB_ERROR"));
        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(), Stage.DOCUMENT,
                        retryId, OffsetDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThat(reload(seed).getErrorCode()).isEqualTo("DB_ERROR");
        assertThat(reload(seed).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.DOCUMENT)).isEmpty();
    }

    @Test
    @DisplayName("동시 재시도 중 하나만 저장하고 최초 실패 회신과 최초 성공을 분리한다")
    void serializesDocumentRetries() throws Exception {
        Seed seed = seed(owner());
        service.complete(seed.eventId(), failure(seed, "DOCUMENT_ANALYSIS", "INTERNAL"));
        var tx = new TransactionTemplate(transactionManager);
        var winners = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        Runnable retry = () -> tx.executeWithoutResult(status -> attemptService.retryFailed(
                seed.postingPublicId(), seed.applicantId(), Stage.DOCUMENT,
                UUID.randomUUID().toString(), OffsetDateTime.now()).ifPresent(a -> winners.add(a.getEventId())));
        runConcurrently(retry, retry);
        assertThat(winners).hasSize(1);
        assertThat(readiness(seed).analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_ANALYZING);
        service.complete(seed.eventId(), success(seed, "개발", "이전", "pdf", null));
        assertThat(reload(seed).isRequested()).isTrue();
        service.complete(winners.element(), success(seed, "개발", "백엔드", "pdf", null));
        retry.run();
        assertThat(winners).hasSize(1);
        assertThat(readiness(seed).role()).isEqualTo("백엔드");
        assertThat(reload(seed).getEventId()).isEqualTo(seed.eventId());
        assertThat(attempts.findByEventId(seed.eventId()).orElseThrow().getErrorCode()).isEqualTo("INTERNAL");
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.DOCUMENT)).contains(winners.element());
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.JD)).isPresent();
    }

    @Test
    @DisplayName("시도 이력이 없던 실패도 보존하고 다른 소유자의 재시도를 거절한다")
    void retriesLegacyFailure() {
        Seed seed = seed(owner());
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> reload(seed).markFailed("DOCUMENT_ANALYSIS", "INTERNAL",
                "unavailable", "FILE_ERROR", OffsetDateTime.now()));
        tx.executeWithoutResult(status -> {
            assertThat(attemptService.retryFailed(seed.postingPublicId(), -1L, Stage.DOCUMENT,
                    UUID.randomUUID().toString(), OffsetDateTime.now())).isEmpty();
            assertThat(attemptService.retryFailed(seed.postingPublicId(), seed.applicantId(), Stage.DOCUMENT,
                    UUID.randomUUID().toString(), OffsetDateTime.now())).isPresent();
        });
        assertThat(attempts.findByEventId(seed.eventId()).orElseThrow().getPortfolioIssue()).isEqualTo("FILE_ERROR");
        assertThat(reload(seed).getPortfolioIssue()).isNull();
    }

    @Test
    @DisplayName("DB가 동일 공고와 단계의 중복 성공 인정을 거절한다")
    void uniqueAcceptedAttempt() {
        Seed seed = seed(owner());
        service.complete(seed.eventId(), success(seed, "개발", "백엔드", "pdf", null));
        Seed second = resubmit(seed);
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var row = reload(second);
            var duplicate = PostingAnalysisAttempt.first(row);
            row.markSucceeded("개발", "다른 직무", "pdf", null, OffsetDateTime.now());
            duplicate.finishDocument(row);
            attempts.saveAndFlush(duplicate);
        })).hasStackTraceContaining("uk_posting_stage_accepted");
        assertThat(attemptService.acceptedEventId(seed.postingId(), Stage.DOCUMENT)).contains(seed.eventId());
    }

    @Test
    @DisplayName("인정 조건을 갖춘 성공 회신을 실제 행에 저장하고, 판정은 그 행으로 COMPLETED·면접 가능이다")
    void storesSuccessInDatabase() {
        // given
        Seed seed = seed(owner());

        // when
        service.complete(seed.eventId(), success(seed, "개발", "백엔드", "pdf", null));

        // then
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(saved.getJob()).isEqualTo("개발");
        assertThat(saved.getRole()).isEqualTo("백엔드");
        assertThat(saved.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(saved.getPortfolioIssue()).isNull();
        assertThat(saved.getErrorStage()).isNull();
        assertThat(saved.getFinishedAt()).isNotNull();
        InterviewReadiness readiness = readiness(seed);
        assertThat(readiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.COMPLETED);
        assertThat(readiness.available()).isTrue();
        assertThat(readiness.guidance()).isNull();
        assertThat(readiness.documentAnalysisId()).isEqualTo(saved.getDocumentAnalysisId());
        assertThat(readiness.job()).isEqualTo("개발");
        assertThat(readiness.role()).isEqualTo("백엔드");
    }

    @Test
    @DisplayName("job·role이 빠진 성공 회신은 FAILED·RESULT_ACCEPTANCE/JOB_ROLE_UNRESOLVED로 저장하고 AI 원문을 보존하며 면접을 막는다")
    void rejectsSuccessWithoutJobRole() {
        // given
        Seed seed = seed(owner());

        // when
        service.complete(seed.eventId(), success(seed, null, "백엔드", "pdf", null));

        // then
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(saved.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(saved.getErrorCode()).isEqualTo("JOB_ROLE_UNRESOLVED");
        assertThat(saved.getJob()).isNull();
        assertThat(saved.getRole()).isEqualTo("백엔드");
        assertThat(saved.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(saved.getFinishedAt()).isNotNull();
        InterviewReadiness readiness = readiness(seed);
        assertThat(readiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_FAILED);
        assertThat(readiness.available()).isFalse();
        assertThat(readiness.guidance()).isEqualTo(PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED);
        assertThat(readiness.retryable()).isTrue();
        assertThat(readiness.documentAnalysisId()).isNull();
        assertThat(readiness.role()).isNull();
    }

    @Test
    @DisplayName("첨부 PDF를 쓰지 못한 성공 회신(unavailable+issue)은 PORTFOLIO_NOT_ANALYZED로 저장하고 원문을 보존한다")
    void rejectsSuccessWithAttachedPdfNotAnalyzed() {
        // given
        Seed seed = seed(owner());

        // when
        service.complete(seed.eventId(), success(seed, "개발", "백엔드", "unavailable", "PDF_ENCRYPTED"));

        // then
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(saved.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(saved.getErrorCode()).isEqualTo("PORTFOLIO_NOT_ANALYZED");
        assertThat(saved.getJob()).isEqualTo("개발");
        assertThat(saved.getPortfolioStatus()).isEqualTo("unavailable");
        assertThat(saved.getPortfolioIssue()).isEqualTo("PDF_ENCRYPTED");
        assertThat(readiness(seed).guidance()).isEqualTo(PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED);
    }

    @Test
    @DisplayName("PDF 없는 제출본은 none일 때만 인정하고 pdf로 온 성공은 PORTFOLIO_NOT_ANALYZED로 거절한다")
    void judgesPortfolioOfSubmissionWithoutPdf() {
        // given
        Applicant owner = owner();
        Seed rejected = seed(owner, null);
        Seed accepted = seed(owner, null);

        // when
        service.complete(rejected.eventId(), success(rejected, "개발", "백엔드", "pdf", null));
        service.complete(accepted.eventId(), success(accepted, "개발", "백엔드", "none", null));

        // then
        assertThat(reload(rejected).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(reload(rejected).getErrorCode()).isEqualTo("PORTFOLIO_NOT_ANALYZED");
        assertThat(reload(accepted).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(readiness(accepted).available()).isTrue();
    }

    @Test
    @DisplayName("공고에 성공이 있으면 재제출로 생긴 다른 행에 늦게 온 성공·실패 회신을 무시하고, 그 행은 REQUESTED·판정은 최초 성공 그대로다")
    void ignoresLateRepliesAfterFirstSuccess() {
        // given
        Seed first = seed(owner());
        service.complete(first.eventId(), success(first, "개발", "백엔드", "pdf", null));
        PostingDocumentAnalysis succeeded = reload(first);
        Seed second = resubmit(first);

        // when
        service.complete(second.eventId(), success(second, "기획", "PM", "pdf", null));
        service.complete(second.eventId(), failure(second, "ANALYZE", "MODEL_TIMEOUT"));

        // then
        assertThat(reload(second).isRequested()).isTrue();
        assertThat(reload(second).getJob()).isNull();
        assertThat(reload(second).getFinishedAt()).isNull();
        PostingDocumentAnalysis kept = reload(first);
        assertThat(kept.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(kept.getJob()).isEqualTo("개발");
        assertThat(kept.getFinishedAt()).isEqualTo(succeeded.getFinishedAt());
        InterviewReadiness readiness = readiness(first);
        assertThat(readiness.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.COMPLETED);
        assertThat(readiness.documentAnalysisId()).isEqualTo(kept.getDocumentAnalysisId());
        assertThat(readiness.job()).isEqualTo("개발");
    }

    @Test
    @DisplayName("실패한 뒤 새 제출본 행으로 온 성공은 인정된다. 같은 조합의 새 행은 유일 제약으로 만들 수 없다(#265·#207 범위)")
    void acceptsSuccessAfterFailedAttempt() {
        // given
        Seed first = seed(owner());
        service.complete(first.eventId(), failure(first, "ANALYZE", "MODEL_TIMEOUT"));
        assertThat(readiness(first).retryable()).isTrue();
        Seed second = resubmit(first);

        // when
        service.complete(second.eventId(), success(second, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(first).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(reload(second).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        InterviewReadiness readiness = readiness(first);
        assertThat(readiness.available()).isTrue();
        assertThat(readiness.documentAnalysisId()).isEqualTo(reload(second).getDocumentAnalysisId());
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            PostingJdAnalysis jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(first.postingId(), 1).orElseThrow();
            PostingDocumentSubmission submission = submissions
                    .findByJobPosting_JobPostingIdAndSubmissionVersion(first.postingId(), 1).orElseThrow();
            analyses.saveAndFlush(PostingDocumentAnalysis.request(submission, jd, UUID.randomUUID().toString(),
                    OffsetDateTime.now()));
        })).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("최초 성공 조회는 finished_at 오름차순, 같으면 PK 오름차순으로 첫 행을 고른다")
    void firstSuccessQueryOrdersByFinishedAtThenId() {
        // given: 정상 수신으로는 한 공고에 성공이 둘 생기지 않으므로 엔티티로 직접 만든다
        Seed first = seed(owner());
        Seed second = resubmit(first);
        Seed third = resubmit(second);
        OffsetDateTime early = OffsetDateTime.parse("2026-12-01T10:00:00+09:00");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            reload(first).markSucceeded("개발", "A", "pdf", null, early.plusMinutes(1));
            reload(third).markSucceeded("개발", "C", "pdf", null, early);
            reload(second).markSucceeded("개발", "B", "pdf", null, early);
        });

        // when
        PostingDocumentAnalysis found = analyses
                .findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
                        first.postingId(), PostingDocumentAnalysisStatus.SUCCEEDED).orElseThrow();

        // then
        assertThat(found.getEventId()).isEqualTo(second.eventId());
        assertThat(analyses.findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(first.postingId())
                .orElseThrow().getEventId()).isEqualTo(third.eventId());
    }

    @Test
    @DisplayName("전체 실패 회신을 error_stage·error_code·portfolio_status로 저장한다")
    void storesFailureInDatabase() {
        // given
        Seed seed = seed(owner());

        // when
        service.complete(seed.eventId(), failure(seed, "PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED"));

        // then
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(saved.getErrorStage()).isEqualTo("PORTFOLIO_DOWNLOAD");
        assertThat(saved.getErrorCode()).isEqualTo("S3_ACCESS_DENIED");
        assertThat(saved.getPortfolioStatus()).isEqualTo("unavailable");
        assertThat(saved.getJob()).isNull();
        assertThat(saved.getFinishedAt()).isNotNull();
    }

    @Test
    @DisplayName("다른 소유자의 applicant_id로 온 회신은 반영하지 않는다")
    void ignoresOtherOwner() {
        // given
        Seed seed = seed(owner());
        Long stranger = owner().getApplicantId();

        // when
        service.complete(seed.eventId(), new PostingDocumentAnalysisCompletedData(stranger, seed.postingPublicId(),
                1, 1, Outcome.SUCCEEDED, null, JdStatus.OK, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(seed).isRequested()).isTrue();
    }

    @Test
    @DisplayName("같은 사용자의 공고 A·B에 요청 행이 있을 때 B의 회신은 A를 바꾸지 않고, 각자 독립적으로 반영된다")
    void isolatesPostings() {
        // given
        Applicant owner = owner();
        Seed a = seed(owner);
        Seed b = seed(owner);

        // when: B의 요청 ID로 A 공고를 가리키거나, A의 요청 ID로 B 공고를 가리키는 회신
        service.complete(b.eventId(), success(a, "개발", "백엔드", "pdf", null));
        service.complete(a.eventId(), success(b, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(a).isRequested()).isTrue();
        assertThat(reload(b).isRequested()).isTrue();

        // when: 각자 맞는 회신
        service.complete(b.eventId(), failure(b, "ANALYZE", "MODEL_TIMEOUT"));
        assertThat(reload(a).isRequested()).isTrue();
        service.complete(a.eventId(), success(a, "기획", "PM", "pdf", null));

        // then
        assertThat(reload(b).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(reload(b).getErrorCode()).isEqualTo("MODEL_TIMEOUT");
        assertThat(reload(a).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(reload(a).getJob()).isEqualTo("기획");
        assertThat(reload(a).getErrorCode()).isNull();
        assertThat(readiness(a).available()).isTrue();
        assertThat(readiness(b).analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_FAILED);
    }

    @Test
    @DisplayName("공고를 고쳐 JD 버전이 오른 뒤 이전 JD 버전의 늦은 회신은 과거 요청 행에 기록하지 않는다")
    void ignoresLateReplyForOldJdVersion() {
        // given
        Seed seed = seed(owner());
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                postings.findById(seed.postingId()).orElseThrow().update("회사", "직무", "바뀐 본문", null));

        // when
        service.complete(seed.eventId(), success(seed, "개발", "백엔드", "pdf", null));

        // then
        assertThat(postings.findById(seed.postingId()).orElseThrow().getJdVersion()).isEqualTo(2);
        assertThat(reload(seed).isRequested()).isTrue();
    }

    @Test
    @DisplayName("재제출로 제출 버전이 오른 뒤 이전 제출 버전의 늦은 회신은 과거 행에도 새 행에도 기록하지 않는다")
    void ignoresLateReplyForOldSubmissionVersion() {
        // given
        Seed first = seed(owner());
        Seed second = resubmit(first);

        // when
        service.complete(first.eventId(), success(first, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(first).isRequested()).isTrue();
        assertThat(reload(second).isRequested()).isTrue();

        // when: 최신 제출본 회신은 반영된다
        service.complete(second.eventId(), success(second, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(second).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(reload(first).isRequested()).isTrue();
    }

    @Test
    @DisplayName("같은 완료 이벤트를 두 번 받아도 두 번째는 무변경이고 예외가 없다")
    void ignoresDuplicate() {
        // given
        Seed seed = seed(owner());
        PostingDocumentAnalysisCompletedData data = success(seed, "개발", "백엔드", "pdf", null);
        service.complete(seed.eventId(), data);
        OffsetDateTime finishedAt = reload(seed).getFinishedAt();

        // when / then
        assertThatCode(() -> service.complete(seed.eventId(), data)).doesNotThrowAnyException();
        assertThat(reload(seed).getFinishedAt()).isEqualTo(finishedAt);
    }

    @Test
    @DisplayName("성공 후 실패, 실패 후 성공처럼 순서가 뒤바뀐 회신은 먼저 반영된 결과를 덮지 않는다")
    void keepsFirstResultWhenRepliesCross() {
        // given
        Applicant owner = owner();
        Seed succeeded = seed(owner);
        Seed failed = seed(owner);
        service.complete(succeeded.eventId(), success(succeeded, "개발", "백엔드", "pdf", null));
        service.complete(failed.eventId(), failure(failed, "ANALYZE", "MODEL_TIMEOUT"));

        // when
        service.complete(succeeded.eventId(), failure(succeeded, "ANALYZE", "MODEL_TIMEOUT"));
        service.complete(failed.eventId(), success(failed, "개발", "백엔드", "pdf", null));

        // then
        assertThat(reload(succeeded).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(reload(succeeded).getErrorCode()).isNull();
        assertThat(reload(failed).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(reload(failed).getJob()).isNull();
    }

    // ===================== 동시 회신(공고 행 잠금) =====================

    @Test
    @DisplayName("같은 요청 행에 성공 회신 두 건이 동시에 와도 하나만 반영되고 공고의 SUCCEEDED는 1건이며 예외가 없다")
    void concurrentDuplicateRepliesApplyOnce() throws Exception {
        // given: 서로 다른 두 REQUESTED 행은 둘 다 현재 조합일 수 없으므로(유일 제약) 같은 행에 중복 회신을 동시에 보낸다
        Seed seed = seed(owner());
        PostingDocumentAnalysisCompletedData first = success(seed, "개발", "백엔드", "pdf", null);
        PostingDocumentAnalysisCompletedData second = success(seed, "기획", "PM", "pdf", null);

        // when
        runConcurrently(() -> service.complete(seed.eventId(), first), () -> service.complete(seed.eventId(), second));

        // then
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(List.of("개발", "기획")).contains(saved.getJob());
        assertThat(saved.getRole()).isEqualTo("개발".equals(saved.getJob()) ? "백엔드" : "PM");
        assertThat(succeededCount(seed)).isEqualTo(1);
        assertThat(readiness(seed).documentAnalysisId()).isEqualTo(saved.getDocumentAnalysisId());
    }

    @Test
    @DisplayName("같은 공고의 두 REQUESTED 행(이전 제출본·최신 제출본)에 성공 회신이 동시에 오면 SUCCEEDED 1건, REQUESTED 1건이다")
    void concurrentRepliesToTwoRowsLeaveOneSucceeded() throws Exception {
        // given: (1,1)과 (1,2) 두 요청 행. 같은 조합의 두 행은 유일 제약으로 만들 수 없다
        Seed old = seed(owner());
        Seed latest = resubmit(old);

        // when
        runConcurrently(() -> service.complete(old.eventId(), success(old, "개발", "백엔드", "pdf", null)),
                () -> service.complete(latest.eventId(), success(latest, "개발", "백엔드", "pdf", null)));

        // then
        assertThat(reload(latest).getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(reload(old).isRequested()).isTrue();
        assertThat(reload(old).getFinishedAt()).isNull();
        assertThat(succeededCount(old)).isEqualTo(1);
    }

    // ===================== 브로커 경로(시험용 AI 응답) =====================

    @Test
    @DisplayName("브로커로 받은 성공 완료 이벤트를 실제 리스너가 처리해 행을 SUCCEEDED로 바꾼다")
    void appliesCompletionFromBroker() {
        // given
        Seed seed = seed(owner());
        Map<String, Object> data = payload(seed);

        // when
        send(seed.eventId(), data);

        // then
        await().atMost(Duration.ofSeconds(10)).until(() -> !reload(seed).isRequested());
        PostingDocumentAnalysis saved = reload(seed);
        assertThat(saved.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(saved.getJob()).isEqualTo("개발");
        assertThat(saved.getPortfolioStatus()).isEqualTo("pdf");
    }

    @Test
    @DisplayName("브로커로 같은 완료 이벤트가 두 번 오거나, 성공 뒤 다른 행의 늦은 회신이 와도 성공 행은 그대로이고 늦은 행은 REQUESTED다")
    void ignoresDuplicateAndLateRepliesFromBroker() {
        // given
        Seed first = seed(owner());
        Map<String, Object> data = payload(first);
        send(first.eventId(), data);
        await().atMost(Duration.ofSeconds(10)).until(() -> !reload(first).isRequested());
        PostingDocumentAnalysis succeeded = reload(first);
        Seed second = resubmit(first);
        Map<String, Object> late = payload(second);
        late.put("job", "기획");

        // when: 중복 회신, 늦은 성공 회신 다음에 형식 오류 이벤트를 보내 앞선 메시지가 모두 처리됐음을 확인한다
        send(first.eventId(), data);
        send(second.eventId(), late);
        awaitDeadLetter(sendMalformed(second));

        // then
        PostingDocumentAnalysis kept = reload(first);
        assertThat(kept.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(kept.getFinishedAt()).isEqualTo(succeeded.getFinishedAt());
        assertThat(kept.getJob()).isEqualTo("개발");
        assertThat(reload(second).isRequested()).isTrue();
        assertThat(reload(second).getJob()).isNull();
    }

    @Test
    @DisplayName("형식이 잘못된 완료 이벤트는 spring.domain.events.dlq로 가고 행은 그대로다")
    void sendsMalformedCompletionToDlq() {
        // given
        Seed seed = seed(owner());
        Map<String, Object> data = payload(seed);
        data.put("applicant_id", String.valueOf(seed.applicantId()));

        // when
        String resultEventId = send(seed.eventId(), data);

        // then
        JsonNode dead = awaitDeadLetter(resultEventId);
        assertThat(dead.path("event_type").asText()).isEqualTo(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED.name());
        assertThat(reload(seed).isRequested()).isTrue();

        // 이어서 온 올바른 회신은 정상 처리된다(리스너가 멈추지 않는다)
        send(seed.eventId(), payload(seed));
        await().atMost(Duration.ofSeconds(10)).until(() -> !reload(seed).isRequested());
    }

    // ===================== 준비 =====================

    private record Seed(Long applicantId, String applicantPublicId, Long postingId, String postingPublicId,
                        int jdVersion, int submissionVersion, String eventId, String portfolioKey) {
    }

    private Applicant owner() {
        return applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build());
    }

    /** JD 1 성공, PDF를 첨부한 제출본 1, (1,1) 요청 행을 가진 공고. */
    private Seed seed(Applicant owner) {
        return seed(owner, "portfolios/" + UUID.randomUUID() + ".pdf");
    }

    /** portfolioKey가 null이면 PDF 없는 제출본이다(현재 제출 API는 PDF 필수라 엔티티로만 만든다). */
    private Seed seed(Applicant owner, String portfolioKey) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            ApplicantJobPosting posting = postings.save(ApplicantJobPosting.builder().applicant(owner)
                    .companyName("회사").positionName("직무").description("본문").build());
            PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, UUID.randomUUID().toString(), OffsetDateTime.now());
            jd.succeed(JdStatus.OK, null);
            jdAnalyses.save(jd);
            return request(owner, posting, jd, 1, portfolioKey);
        });
    }

    /** 같은 공고·JD 1에 새 제출본(submission+1)과 요청 행을 만든다. */
    private Seed resubmit(Seed previous) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            ApplicantJobPosting posting = postings.findById(previous.postingId()).orElseThrow();
            PostingJdAnalysis jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(posting.getJobPostingId(),
                    previous.jdVersion()).orElseThrow();
            return request(posting.getApplicant(), posting, jd, previous.submissionVersion() + 1,
                    previous.portfolioKey());
        });
    }

    private Seed request(Applicant owner, ApplicantJobPosting posting, PostingJdAnalysis jd, int submissionVersion,
                         String portfolioKey) {
        PostingDocumentSubmission submission = submissions.save(PostingDocumentSubmission.submit(posting,
                submissionVersion, Map.of("essay", List.of()), "hash-" + submissionVersion, portfolioKey,
                OffsetDateTime.now()));
        String eventId = UUID.randomUUID().toString();
        analyses.save(PostingDocumentAnalysis.request(submission, jd, eventId, OffsetDateTime.now()));
        return new Seed(owner.getApplicantId(), owner.getPublicId(), posting.getJobPostingId(), posting.getPublicId(),
                jd.getJdVersion(), submissionVersion, eventId, portfolioKey);
    }

    /** 두 작업을 시작 신호에 맞춰 동시에 실행하고, 둘 다 예외 없이 끝났는지 확인한다. */
    private void runConcurrently(Runnable left, Runnable right) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new java.util.ArrayList<>();
            for (Runnable task : List.of(left, right)) {
                futures.add(executor.submit((Callable<Object>) () -> {
                    ready.countDown();
                    start.await();
                    task.run();
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Object> future : futures) {
                assertThatCode(() -> future.get(30, TimeUnit.SECONDS)).doesNotThrowAnyException();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private long succeededCount(Seed seed) {
        return analyses.findAll().stream()
                .filter(row -> row.getJobPosting().getJobPostingId().equals(seed.postingId()))
                .filter(PostingDocumentAnalysis::isSucceeded)
                .count();
    }

    private InterviewReadiness readiness(Seed seed) {
        return readinessService.evaluate(seed.applicantPublicId(), seed.postingPublicId());
    }

    private PostingDocumentAnalysis reload(Seed seed) {
        return analyses.findByEventId(seed.eventId()).orElseThrow();
    }

    private PostingDocumentAnalysisCompletedData success(Seed seed, String job, String role, String portfolioStatus,
                                                         String portfolioIssue) {
        return new PostingDocumentAnalysisCompletedData(seed.applicantId(), seed.postingPublicId(), seed.jdVersion(),
                seed.submissionVersion(), Outcome.SUCCEEDED, null, JdStatus.OK, job, role, portfolioStatus,
                portfolioIssue);
    }

    private PostingDocumentAnalysisCompletedData failure(Seed seed, String stage, String code) {
        return new PostingDocumentAnalysisCompletedData(seed.applicantId(), seed.postingPublicId(), seed.jdVersion(),
                seed.submissionVersion(), Outcome.FAILED, new Failure(stage, code), null, null, null,
                "unavailable", null);
    }

    /** 시험용 AI 응답 data. */
    private Map<String, Object> payload(Seed seed) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", seed.applicantId());
        data.put("posting_public_id", seed.postingPublicId());
        data.put("jd_version", seed.jdVersion());
        data.put("submission_version", seed.submissionVersion());
        data.put("outcome", "SUCCEEDED");
        data.put("error", null);
        data.put("jd_status", "OK");
        data.put("job", "개발");
        data.put("role", "백엔드");
        data.put("portfolio_status", "pdf");
        data.put("portfolio_issue", null);
        return data;
    }

    private String send(String correlationId, Map<String, Object> data) {
        String eventId = UUID.randomUUID().toString();
        var envelope = EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, data, eventId, correlationId);
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED), envelope);
        return eventId;
    }

    /** applicant_id 형식이 틀려 DLQ로 가는 완료 이벤트를 보낸다. 리스너는 한 소비자라 앞선 메시지 다음에 처리된다. */
    private String sendMalformed(Seed seed) {
        Map<String, Object> data = payload(seed);
        data.put("applicant_id", String.valueOf(seed.applicantId()));
        return send(seed.eventId(), data);
    }

    private JsonNode awaitDeadLetter(String eventId) {
        JsonNode[] found = new JsonNode[1];
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            Message message;
            while ((message = rabbit.receive(rabbitProperties.springDlq(), 200)) != null) {
                JsonNode body = readTree(message.getBody());
                if (eventId.equals(body.path("event_id").asText())) {
                    found[0] = body;
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    private JsonNode readTree(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
