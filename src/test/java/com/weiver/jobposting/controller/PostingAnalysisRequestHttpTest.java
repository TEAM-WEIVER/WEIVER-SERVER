package com.weiver.jobposting.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.applicant.controller.ApplicationResumeController;
import com.weiver.applicant.controller.MasterResumeController;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeService;
import com.weiver.essay.controller.ApplicantJobPostingEssayController;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.common.UserRole;
import com.weiver.global.config.CorsConfig;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.config.SecurityConfig;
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
import com.weiver.global.exception.handler.GlobalExceptionHandler;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.csrf.CsrfCookieFilter;
import com.weiver.global.security.handler.SecurityErrorResponseWriter;
import com.weiver.global.security.jwt.BearerTokenResolver;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.jwt.repository.BlacklistTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import com.weiver.jobposting.service.PostingDocumentSnapshotService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.PostingAnalysisPublishHelper;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import com.weiver.portfolio.controller.ApplicationPortfolioController;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #265 '분석하기'·'다시 시도'와 공고별 편집 잠금을 실제 HTTP와 PostgreSQL 15·RabbitMQ 4.2 컨테이너로 검증한다.
 * S3는 메모리 대역이고, AI 서버 대신 테스트가 완료 회신을 보낸다(JD는 서비스 직접 호출, 서류는 브로커).
 */
@SpringBootTest(classes = PostingAnalysisRequestHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/posting-analysis-request-http-test.yaml",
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
                "weiver.rabbitmq.ai-dlq=ai.domain.events.dlq",
                "jwt.secret=posting-analysis-request-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class PostingAnalysisRequestHttpTest {

    private static final String POSTINGS = "/api/job-postings";
    private static final EventType JD_REQUESTED = EventType.POSTING_JD_ANALYSIS_REQUESTED;
    private static final EventType DOCUMENT_REQUESTED = EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED;

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties(RabbitMqProperties.class)
    @Import({PostingAnalysisPublishHelper.class, ApplicantJobPostingController.class, ApplicantJobPostingService.class, ApplicantProvider.class,
            PostingEditLockService.class, PostingAnalysisAttemptService.class,
            PostingAnalysisRequestController.class, PostingAnalysisRequestService.class,
            PostingDocumentSubmissionController.class, PostingDocumentSubmissionService.class,
            PostingDocumentSnapshotService.class, PostingDocumentAnalysisRequestService.class,
            PostingJdAnalysisService.class, PostingJdAnalysisCompletedHandler.class,
            PostingDocumentAnalysisResultService.class, PostingDocumentAnalysisCompletedHandler.class,
            RabbitTopologyConfig.class, RabbitMessageConfig.class, DomainEventPublisher.class,
            DomainEventListener.class, DomainEventDispatcher.class, EventEnvelopeValidator.class,
            ApplicationResumeController.class, MasterResumeController.class, ResumeService.class, ResumeItemService.class,
            ApplicantJobPostingEssayController.class, ApplicantJobPostingEssayService.class,
            ApplicationPortfolioController.class, ApplicationPortfolioService.class,
            GlobalExceptionHandler.class, CookieProvider.class,
            JpaAuditingConfig.class, QueryDslConfig.class, SecurityConfig.class, CorsConfig.class,
            CsrfCookieFilter.class, JwtAuthenticationFilter.class, JwtTokenProvider.class,
            BearerTokenResolver.class, SecurityErrorResponseWriter.class})
    static class HttpTestConfig {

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

    @Autowired private TestRestTemplate http;
    @Autowired private ApplicantRepository applicants;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private RabbitTemplate rabbit;
    @Autowired private RabbitMqProperties rabbitProperties;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PostingJdAnalysisService jdService;
    @Autowired private PostingJdAnalysisRepository jdAnalyses;
    @Autowired private PostingAnalysisRequestService analysisRequests;
    /** 기본은 실제 동작. 재시도 대상 불일치 테스트에서만 결과를 바꾼다(테스트마다 초기화된다). */
    @MockitoSpyBean private PostingAnalysisAttemptService attemptService;

    @MockitoBean private BlacklistTokenRepository blacklist;
    @MockitoBean private TokenVersionRepository tokenVersions;
    @MockitoBean private S3Service s3;

    /** 대역 S3에 남아 있는 객체 키 → 원본 파일명. */
    private final Map<String, String> files = new ConcurrentHashMap<>();
    /** 지금까지 올린 모든 객체 키 → 원본 파일명(삭제해도 남는다). */
    private final Map<String, String> uploaded = new ConcurrentHashMap<>();

    @BeforeEach
    void configureStorageDouble() {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        when(s3.privateUpload(any(), anyString(), eq(MediaType.APPLICATION_PDF_VALUE))).thenAnswer(invocation -> {
            MultipartFile file = invocation.getArgument(0);
            String key = "portfolios/" + UUID.randomUUID() + ".pdf";
            files.put(key, file.getOriginalFilename());
            uploaded.put(key, file.getOriginalFilename());
            return key;
        });
        when(s3.resolveObjectLocation(anyString())).thenAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        doAnswer(invocation -> {
            files.remove(invocation.getArgument(0, String.class));
            return null;
        }).when(s3).deleteFileQuietly(anyString());
    }

    // ===================== 1. 자동 발행 없음 =====================

    @Test
    @DisplayName("1. 공고 등록·수정, 이력서 생성(마스터 불러오기)·항목 쓰기, 자기소개서 임시·최종, 포트폴리오 등록·교체, 서류 제출은 AI 분석 이벤트를 하나도 만들지 않는다")
    void editsPublishNothing() {
        Owner owner = owner();
        assertThat(post(owner.auth(), "/api/resumes/master/certificates",
                "{\"certificateName\":\"마스터 자격증\",\"acquisitionDate\":\"2024-05-01\"}").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        String posting = createPosting(owner.auth(), "회사 A");
        assertThat(patchPosting(owner.auth(), posting, "{\"description\":\"바뀐 본문\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        JsonNode resume = post(owner.auth(), POSTINGS + "/" + posting + "/resume", "{\"source\":\"MASTER\"}").getBody();
        assertThat(resume.at("/data/certificates/0/certificateName").asText()).isEqualTo("마스터 자격증");
        long certificateId = resume.at("/data/certificates/0/certificateId").asLong();
        assertThat(addCertificate(owner.auth(), posting, "SQLD").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(updateCertificate(owner.auth(), posting, certificateId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deleteCertificate(owner.auth(), posting, certificateId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saveDraftEssay(owner.auth(), posting).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saveFinalEssay(owner.auth(), posting, "최종 답변").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(writePortfolio(owner.auth(), HttpMethod.POST, posting, "포트폴리오", "a.pdf").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, null, "b.pdf").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(accepted(submit(owner.auth(), posting)).path("analysisStatus").asText()).isEqualTo("NOT_REQUESTED");

        expectRequests(posting, JD_REQUESTED, 0);
        expectRequests(posting, DOCUMENT_REQUESTED, 0);
        assertThat(aiRequests.getOrDefault(posting, List.of())).isEmpty();
        assertThat(count("posting_jd_analyses", posting)).isZero();
        assertThat(count("posting_analysis_attempts", posting)).isZero();
    }

    // ===================== 2. 동시 클릭 =====================

    @Test
    @DisplayName("2. 분석하기를 동시에 여러 번 눌러도 JD 요청은 1건이고 나머지는 409 POSTING_ANALYSIS_IN_PROGRESS다")
    void concurrentClicksRequestOnce() throws Exception {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        int clicks = 4;
        CyclicBarrier start = new CyclicBarrier(clicks);
        List<ResponseEntity<JsonNode>> responses = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < clicks; i++) {
                futures.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return analyze(owner.auth(), posting);
                }));
            }
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                responses.add(future.get(20, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.ACCEPTED).hasSize(1);
        responses.stream().filter(r -> r.getStatusCode() != HttpStatus.ACCEPTED)
                .forEach(r -> assertError(r, HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS"));
        expectRequests(posting, JD_REQUESTED, 1);
        assertThat(count("posting_document_submissions", posting)).isEqualTo(1);
        assertThat(count("posting_jd_analyses", posting)).isEqualTo(1);
        assertThat(count("posting_analysis_attempts", posting)).isEqualTo(1);
    }

    // ===================== 3. 롤백 =====================

    @Test
    @DisplayName("3. 분석하기 트랜잭션이 롤백되면 제출본·요청 행·시도와 AI 이벤트가 모두 남지 않는다")
    void rollbackPublishesNothing() {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(analysisRequests.request(owner.publicId(), posting).requestedStage()).isEqualTo(Stage.JD);
            assertThat(count("posting_jd_analyses", posting)).isEqualTo(1);
            status.setRollbackOnly();
        });

        expectRequests(posting, JD_REQUESTED, 0);
        assertThat(count("posting_document_submissions", posting)).isZero();
        assertThat(count("posting_jd_analyses", posting)).isZero();
        assertThat(count("posting_analysis_attempts", posting)).isZero();
        // 롤백 뒤에도 정상적으로 다시 요청할 수 있다.
        accepted(analyze(owner.auth(), posting));
        expectRequests(posting, JD_REQUESTED, 1);
    }

    // ===================== 4. 완료 후 재요청 =====================

    @Test
    @DisplayName("4. 서류 분석 최초 성공 뒤 분석하기는 409 POSTING_ANALYSIS_ALREADY_COMPLETED이고 이벤트를 만들지 않는다")
    void rejectsAfterCompletion() {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        arrange(owner, posting, Phase.COMPLETED);

        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_ALREADY_COMPLETED");
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_ALREADY_COMPLETED");

        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(count("posting_analysis_attempts", posting)).isEqualTo(2);
    }

    // ===================== 5. 같은 입력 재시도 =====================

    @Test
    @DisplayName("5. 같은 입력으로 JD가 실패하면 다시 시도가 새 event_id로 JD를 1건 요청하고, 서류가 실패하면 새 event_id로 서류만 1건 요청한다")
    void retriesWithNewEventIds() {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");

        accepted(analyze(owner.auth(), posting));
        String firstJd = jdRequest(posting, 1).path("event_id").asText();
        failJd(owner, posting, firstJd);
        JsonNode retried = accepted(analyze(owner.auth(), posting));
        assertThat(retried.path("requestedStage").asText()).isEqualTo("JD");
        assertThat(retried.path("analysisStatus").asText()).isEqualTo("JD_ANALYZING");
        List<JsonNode> jdRequests = expectRequests(posting, JD_REQUESTED, 2);
        String secondJd = jdRequests.get(1).path("event_id").asText();
        assertThat(secondJd).isNotEqualTo(firstJd);
        assertThat(jdRequests.get(1).path("data")).isEqualTo(jdRequests.get(0).path("data"));
        // 입력 행의 요청 ID는 최초 값으로 두고 재시도는 시도 이력에 남긴다.
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId(posting), 1).orElseThrow().getEventId())
                .isEqualTo(firstJd);
        assertThat(count("posting_document_submissions", posting)).isEqualTo(1);

        succeedJd(owner, posting, secondJd, PostingJdAnalysis.JdStatus.OK);
        JsonNode firstDocument = documentRequest(posting, 1, 1);
        failDocument(owner, posting, firstDocument);
        JsonNode retriedDocument = accepted(analyze(owner.auth(), posting));
        assertThat(retriedDocument.path("requestedStage").asText()).isEqualTo("DOCUMENT");
        assertThat(retriedDocument.path("analysisStatus").asText()).isEqualTo("DOCUMENT_ANALYZING");

        List<JsonNode> documents = expectRequests(posting, DOCUMENT_REQUESTED, 2);
        assertThat(documents.get(1).path("event_id").asText())
                .isNotEqualTo(firstDocument.path("event_id").asText());
        assertThat(documents.get(1).path("data")).isEqualTo(documents.get(0).path("data"));
        expectRequests(posting, JD_REQUESTED, 2);
        assertThat(count("posting_document_submissions", posting)).isEqualTo(1);
        assertThat(count("posting_analysis_attempts", posting)).isEqualTo(4);
    }

    // ===================== 6. JD 성공 → 서류 자동 연결 =====================

    @ParameterizedTest(name = "jd_status={0}")
    @ValueSource(strings = {"OK", "INSUFFICIENT"})
    @DisplayName("6. JD가 성공(OK·INSUFFICIENT)하면 분석하기에서 확정한 제출본 버전으로 서류 분석을 자동 요청하고, 서류 실패 뒤 분석하기는 JD 없이 서류만 요청한다")
    void chainsDocumentWithPinnedSubmission(String jdStatus) {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        // 분석 전에 제출본 1을 만들고 서류를 고쳐, 분석하기가 새 제출본 2를 확정하게 한다.
        accepted(submit(owner.auth(), posting));
        assertThat(saveFinalEssay(owner.auth(), posting, "고친 답변").getStatusCode()).isEqualTo(HttpStatus.OK);
        accepted(analyze(owner.auth(), posting));
        String jd = jdRequest(posting, 1).path("event_id").asText();
        assertThat(attempts(posting)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("stage", "JD").containsEntry("submission_version", 2));

        succeedJd(owner, posting, jd, PostingJdAnalysis.JdStatus.valueOf(jdStatus));

        JsonNode document = documentRequest(posting, 1, 2);
        assertThat(document.at("/data/essay/0/answer").asText()).isEqualTo("고친 답변");
        failDocument(owner, posting, document);
        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("DOCUMENT");
        expectRequests(posting, DOCUMENT_REQUESTED, 2);
        expectRequests(posting, JD_REQUESTED, 1);
    }

    // ===================== 7. 포트폴리오 미첨부 =====================

    @Test
    @DisplayName("7. 포트폴리오 없이 분석하면 서류 요청의 portfolio가 null이고 portfolio_status=none 성공 회신이 최초 성공으로 반영된다")
    void analyzesWithoutPortfolio() {
        Owner owner = owner();
        String posting = readyPosting(owner, null);

        accepted(analyze(owner.auth(), posting));
        succeedJd(owner, posting, jdRequest(posting, 1).path("event_id").asText(), PostingJdAnalysis.JdStatus.OK);
        JsonNode request = documentRequest(posting, 1, 1);
        assertThat(request.path("data").has("portfolio")).isTrue();
        assertThat(request.at("/data/portfolio").isNull()).isTrue();

        replyDocument(owner, posting, request, documentSuccess("none"));
        awaitDocumentStatus(posting, 1, 1, "SUCCEEDED");

        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.DOCUMENT))
                .contains(request.path("event_id").asText());
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_ALREADY_COMPLETED");
    }

    // ===================== 8. 편집 잠금 행렬 =====================

    /** 분석 단계 상태. */
    enum Phase { NOT_STARTED, JD_REQUESTED, JD_FAILED, DOCUMENT_REQUESTED, DOCUMENT_FAILED, COMPLETED }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Phase.class)
    @DisplayName("8. 상태(시작 전·JD 진행·JD 실패·서류 진행·서류 실패·완료)마다 편집 경로별 허용·거절이 HTTP 상태·errorCode와 같다")
    void lockMatrix(Phase phase) {
        Owner owner = owner();
        String posting = readyPosting(owner, null);
        arrange(owner, posting, phase);
        long certificateId = firstCertificateId(owner, posting);
        // JD 최초 성공이 있으면 서류 분석이 진행 중이어도 공고 수정은 POSTING_JD_LOCKED가 우선이다.
        String postingLock = switch (phase) {
            case NOT_STARTED, JD_FAILED -> null;
            case JD_REQUESTED -> "POSTING_ANALYSIS_IN_PROGRESS";
            case DOCUMENT_REQUESTED, DOCUMENT_FAILED, COMPLETED -> "POSTING_JD_LOCKED";
        };
        String documentLock = switch (phase) {
            case NOT_STARTED, JD_FAILED, DOCUMENT_FAILED -> null;
            case JD_REQUESTED, DOCUMENT_REQUESTED -> "POSTING_ANALYSIS_IN_PROGRESS";
            case COMPLETED -> "POSTING_DOCUMENTS_LOCKED";
        };
        int eventsBefore = aiRequests.getOrDefault(posting, List.of()).size();

        // 공고 노트는 분석 입력이 아니므로 항상 허용한다.
        assertThat(http.exchange(POSTINGS + "/" + posting + "/note", HttpMethod.PUT,
                new HttpEntity<>("{\"note\":\"메모\"}", json(owner.auth())), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        expect(patchPosting(owner.auth(), posting, "{\"description\":\"바뀐 본문\"}"), HttpStatus.OK, postingLock);
        // 공고별 이력서는 이미 있으므로 잠금을 통과하면 기존 규칙대로 RESUME_ALREADY_EXISTS다.
        ResponseEntity<JsonNode> createResume = post(owner.auth(), POSTINGS + "/" + posting + "/resume",
                "{\"source\":\"MASTER\"}");
        assertError(createResume, HttpStatus.CONFLICT, documentLock == null ? "RESUME_ALREADY_EXISTS" : documentLock);
        expect(addCertificate(owner.auth(), posting, "SQLD"), HttpStatus.CREATED, documentLock);
        expect(updateCertificate(owner.auth(), posting, certificateId), HttpStatus.OK, documentLock);
        expect(deleteCertificate(owner.auth(), posting, certificateId), HttpStatus.OK, documentLock);
        expect(saveDraftEssay(owner.auth(), posting), HttpStatus.OK, documentLock);
        expect(saveFinalEssay(owner.auth(), posting, "바꾼 답변"), HttpStatus.OK, documentLock);
        expect(writePortfolio(owner.auth(), HttpMethod.POST, posting, "포트폴리오", "new.pdf"), HttpStatus.CREATED,
                documentLock);
        if (documentLock != null) {
            // 거절된 등록이 올린 파일은 지운다. 교체·삭제 경로가 잠금 검사까지 가도록 행을 직접 넣는다.
            assertThat(files).doesNotContainValue("new.pdf");
            insertPortfolioRow(posting);
        }
        expect(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, "새 제목", null), HttpStatus.OK, documentLock);
        expect(http.exchange(POSTINGS + "/" + posting + "/portfolio", HttpMethod.DELETE,
                new HttpEntity<>(owner.auth()), JsonNode.class), HttpStatus.OK, documentLock);
        expect(submit(owner.auth(), posting), HttpStatus.ACCEPTED, documentLock);

        // 편집 경로는 어떤 상태에서도 AI 이벤트를 만들지 않는다.
        drainAiQueue(500);
        assertThat(aiRequests.getOrDefault(posting, List.of())).hasSize(eventsBefore);
    }

    // ===================== 9. 다른 공고·마스터 이력서 =====================

    @Test
    @DisplayName("9. 공고 A가 잠겨도 같은 사용자의 공고 B 편집과 마스터 이력서 편집은 허용되고, A의 결과는 B에 영향이 없다")
    void lockIsPerPosting() {
        Owner owner = owner();
        String a = readyPosting(owner, "a.pdf");
        String b = readyPosting(owner, "b.pdf");
        accepted(analyze(owner.auth(), a));
        String jdA = jdRequest(a, 1).path("event_id").asText();
        assertError(saveFinalEssay(owner.auth(), a, "A 변경"), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");

        assertThat(patchPosting(owner.auth(), b, "{\"description\":\"B 본문\"}").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(addCertificate(owner.auth(), b, "B 자격증").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(saveFinalEssay(owner.auth(), b, "B 답변").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, b, null, "b2.pdf").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        accepted(submit(owner.auth(), b));
        assertThat(post(owner.auth(), "/api/resumes/master/certificates",
                "{\"certificateName\":\"마스터\",\"acquisitionDate\":\"2024-05-01\"}").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        succeedJd(owner, a, jdA, PostingJdAnalysis.JdStatus.OK);
        documentRequest(a, 1, 1);
        expectRequests(b, JD_REQUESTED, 0);
        expectRequests(b, DOCUMENT_REQUESTED, 0);
        assertThat(count("posting_jd_analyses", b)).isZero();
        assertThat(count("posting_analysis_attempts", b)).isZero();
        // B는 자기 상태(시작 전)대로 분석하기를 받는다.
        assertThat(accepted(analyze(owner.auth(), b)).path("requestedStage").asText()).isEqualTo("JD");
        assertThat(jdRequest(b, 1).at("/data/description").asText()).isEqualTo("B 본문");
        expectRequests(a, JD_REQUESTED, 1);
    }

    // ===================== 10. 거절 응답 =====================

    @Test
    @DisplayName("10. 타인·없는 공고는 404 JOB_POSTING_NOT_FOUND, 이력서·최종 자기소개서가 없으면 409 POSTING_DOCUMENTS_INCOMPLETE(missing)이고 아무것도 남기지 않는다")
    void rejectsInvalidRequests() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");

        assertError(analyze(owner().auth(), posting), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(analyze(owner.auth(), UUID.randomUUID().toString()), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(analyze(bearer(owner.publicId(), UserRole.COMPANY), posting), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertIncomplete(analyze(owner.auth(), posting), "RESUME,ESSAY_FINAL");
        assertThat(saveDraftEssay(owner.auth(), posting).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertIncomplete(analyze(owner.auth(), posting), "RESUME,ESSAY_FINAL");
        assertThat(saveFinalEssay(owner.auth(), posting, "최종 답변").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertIncomplete(analyze(owner.auth(), posting), "RESUME");

        String noEssay = createPosting(owner.auth(), "회사 B");
        createEmptyResume(owner.auth(), noEssay);
        assertIncomplete(analyze(owner.auth(), noEssay), "ESSAY_FINAL");

        for (String target : List.of(posting, noEssay)) {
            expectRequests(target, JD_REQUESTED, 0);
            assertThat(count("posting_document_submissions", target)).isZero();
            assertThat(count("posting_jd_analyses", target)).isZero();
        }
    }

    // ===================== 11. 재시도 대상 불일치 =====================

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Stage.class)
    @DisplayName("11. 다시 연 시도가 확정 제출본과 다르면 409 POSTING_ANALYSIS_NOT_AVAILABLE이고, 다시 연 입력·시도·제출본이 롤백돼 요청 전과 같으며 AI 이벤트가 없다")
    void retryMismatchRollsBack(Stage stage) {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        arrange(owner, posting, stage == Stage.JD ? Phase.JD_FAILED : Phase.DOCUMENT_FAILED);
        Map<String, Object> before = analysisRows(posting);
        int eventsBefore = aiRequests.getOrDefault(posting, List.of()).size();
        // 실제 retryFailed로 입력 행을 다시 열고 시도 행을 저장한 뒤, 다른 제출본에 붙은 시도를 돌려준다.
        PostingAnalysisAttempt other = mock(PostingAnalysisAttempt.class);
        when(other.getSubmissionVersion()).thenReturn(99);
        doAnswer(invocation -> {
            assertThat((Optional<?>) invocation.callRealMethod()).isPresent();
            return Optional.of(other);
        }).when(spyTarget()).retryFailed(anyString(), any(), eq(stage), anyString(), any());

        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_NOT_AVAILABLE");

        assertThat(analysisRows(posting)).isEqualTo(before);
        drainAiQueue(500);
        assertThat(aiRequests.getOrDefault(posting, List.of())).hasSize(eventsBefore);
        String table = stage == Stage.JD ? "posting_jd_analyses" : "posting_document_analyses";
        assertThat(jdbc.queryForList("select status from " + table + " where job_posting_id = ?", String.class,
                postingId(posting))).containsExactly("FAILED");
    }

    // ===================== 12. 거절된 편집은 DB를 바꾸지 않는다 =====================

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Phase.class, names = {"JD_REQUESTED", "DOCUMENT_REQUESTED", "COMPLETED"})
    @DisplayName("12. 잠긴 공고에서 거절된 공고 수정·이력서 생성과 항목 쓰기·자기소개서 저장·포트폴리오 제목 변경과 삭제·서류 제출은 DB 값과 행 수를 바꾸지 않는다")
    void rejectedEditsLeaveDbUnchanged(Phase phase) {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        arrange(owner, posting, phase);
        long certificateId = firstCertificateId(owner, posting);
        Map<String, Object> before = documentRows(posting);
        Map<String, String> filesBefore = Map.copyOf(files);

        assertThat(patchPosting(owner.auth(), posting, """
                {"companyName":"새 회사","positionName":"새 포지션","description":"새 본문","url":"https://new.example.com"}
                """).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(post(owner.auth(), POSTINGS + "/" + posting + "/resume", "{\"source\":\"MASTER\"}").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(addCertificate(owner.auth(), posting, "SQLD").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(updateCertificate(owner.auth(), posting, certificateId).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(deleteCertificate(owner.auth(), posting, certificateId).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(saveDraftEssay(owner.auth(), posting).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(saveFinalEssay(owner.auth(), posting, "바꾼 답변").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, "새 제목", null).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(http.exchange(POSTINGS + "/" + posting + "/portfolio", HttpMethod.DELETE,
                new HttpEntity<>(owner.auth()), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(submit(owner.auth(), posting).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(documentRows(posting)).isEqualTo(before);
        assertThat(files).isEqualTo(filesBefore);
    }

    // ===================== 13. 포트폴리오 교체 거절 =====================

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Phase.class, names = {"JD_REQUESTED", "COMPLETED"})
    @DisplayName("13. 잠긴 공고에서 파일을 바꾸는 포트폴리오 수정이 409로 거절되면 새로 올린 객체는 지우고 기존 파일(키·이름·크기)과 객체는 남긴다")
    void rejectedPortfolioReplaceCleansUpUpload(Phase phase) {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        arrange(owner, posting, phase);
        Map<String, Object> portfolioBefore = jdbc.queryForMap("select title, file_name, file_size, file_key "
                + "from application_portfolios where job_posting_id = ?", postingId(posting));
        String oldKey = (String) portfolioBefore.get("file_key");
        String expectedCode = phase == Phase.COMPLETED ? "POSTING_DOCUMENTS_LOCKED" : "POSTING_ANALYSIS_IN_PROGRESS";

        assertError(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, "새 제목", "new.pdf"),
                HttpStatus.CONFLICT, expectedCode);

        List<String> newKeys = uploaded.entrySet().stream().filter(entry -> entry.getValue().equals("new.pdf"))
                .map(Map.Entry::getKey).toList();
        assertThat(newKeys).as("거절 전에 새 파일을 올렸다").hasSize(1);
        assertThat(files).doesNotContainKey(newKeys.get(0)).containsEntry(oldKey, "a.pdf");
        assertThat(jdbc.queryForMap("select title, file_name, file_size, file_key from application_portfolios "
                + "where job_posting_id = ?", postingId(posting))).isEqualTo(portfolioBefore);
    }

    // ===================== 14. JD INSUFFICIENT + 직무 추론 실패 =====================

    @Test
    @DisplayName("14. JD가 INSUFFICIENT로 성공하고 서류 회신이 JOB_ROLE_UNRESOLVED로 거절되면 JD 최초 성공은 유지돼 공고 수정은 409 POSTING_JD_LOCKED, 서류 편집은 허용되고 보완 뒤 분석하기는 JD 없이 새 제출본으로 서류만 1건 요청한다")
    void insufficientJdWithUnresolvedJobRole() {
        Owner owner = owner();
        String posting = readyPosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        String jd = jdRequest(posting, 1).path("event_id").asText();
        succeedJd(owner, posting, jd, PostingJdAnalysis.JdStatus.INSUFFICIENT);
        JsonNode first = documentRequest(posting, 1, 1);
        Map<String, Object> unresolved = documentSuccess("pdf");
        unresolved.put("jd_status", "INSUFFICIENT");
        unresolved.put("job", null);
        unresolved.put("role", null);
        replyDocument(owner, posting, first, unresolved);
        awaitDocumentStatus(posting, 1, 1, "FAILED");
        assertThat(jdbc.queryForMap("select error_stage, error_code from posting_document_analyses "
                + "where job_posting_id = ?", postingId(posting)))
                .containsEntry("error_stage", "RESULT_ACCEPTANCE").containsEntry("error_code", "JOB_ROLE_UNRESOLVED");

        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.JD)).contains(jd);
        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.DOCUMENT)).isEmpty();
        assertError(patchPosting(owner.auth(), posting, "{\"description\":\"바뀐 본문\"}"), HttpStatus.CONFLICT,
                "POSTING_JD_LOCKED");
        assertThat(addCertificate(owner.auth(), posting, "직무 자격증").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(saveFinalEssay(owner.auth(), posting, "직무를 드러낸 답변").getStatusCode()).isEqualTo(HttpStatus.OK);

        JsonNode retried = accepted(analyze(owner.auth(), posting));
        assertThat(retried.path("requestedStage").asText()).isEqualTo("DOCUMENT");
        JsonNode second = documentRequest(posting, 1, 2);
        assertThat(second.at("/data/essay/0/answer").asText()).isEqualTo("직무를 드러낸 답변");
        expectRequests(posting, DOCUMENT_REQUESTED, 2);
        expectRequests(posting, JD_REQUESTED, 1);
        assertThat(count("posting_document_submissions", posting)).isEqualTo(2);
    }

    // ===================== 상태 준비 =====================

    /** 이미 이력서·최종 자기소개서(필요하면 PDF)가 있는 공고를 지정한 분석 상태로 만든다. */
    private void arrange(Owner owner, String posting, Phase phase) {
        if (phase == Phase.NOT_STARTED) {
            return;
        }
        accepted(analyze(owner.auth(), posting));
        String jd = jdRequest(posting, 1).path("event_id").asText();
        switch (phase) {
            case JD_REQUESTED -> {
            }
            case JD_FAILED -> failJd(owner, posting, jd);
            default -> {
                succeedJd(owner, posting, jd, PostingJdAnalysis.JdStatus.OK);
                JsonNode document = documentRequest(posting, 1, 1);
                if (phase == Phase.DOCUMENT_FAILED) {
                    failDocument(owner, posting, document);
                } else if (phase == Phase.COMPLETED) {
                    boolean hasPdf = !document.at("/data/portfolio").isNull();
                    replyDocument(owner, posting, document, documentSuccess(hasPdf ? "pdf" : "none"));
                    awaitDocumentStatus(posting, 1, 1, "SUCCEEDED");
                }
            }
        }
    }

    private void failJd(Owner owner, String posting, String eventId) {
        jdService.complete(eventId, new PostingJdAnalysisCompletedData(applicantId(owner), posting, 1,
                PostingJdAnalysisCompletedData.Outcome.FAILED,
                new PostingJdAnalysisCompletedData.Failure("JD_ANALYSIS", "INTERNAL"),
                null, null, null, null, List.of(), List.of(), List.of(), List.of()));
    }

    private void succeedJd(Owner owner, String posting, String eventId, PostingJdAnalysis.JdStatus jdStatus) {
        boolean ok = jdStatus == PostingJdAnalysis.JdStatus.OK;
        jdService.complete(eventId, new PostingJdAnalysisCompletedData(applicantId(owner), posting, 1,
                PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null, jdStatus,
                ok ? "개발" : null, ok ? "백엔드" : null, null, List.of(), List.of(), List.of(), List.of()));
    }

    private void failDocument(Owner owner, String posting, JsonNode request) {
        Map<String, Object> data = new HashMap<>();
        data.put("outcome", "FAILED");
        data.put("error", Map.of("stage", "DOCUMENT", "code", "INTERNAL"));
        data.put("portfolio_status", request.at("/data/portfolio").isNull() ? "none" : "pdf");
        replyDocument(owner, posting, request, data);
        awaitDocumentStatus(posting, request.at("/data/jd_version").asInt(),
                request.at("/data/submission_version").asInt(), "FAILED");
    }

    private static Map<String, Object> documentSuccess(String portfolioStatus) {
        Map<String, Object> data = new HashMap<>();
        data.put("outcome", "SUCCEEDED");
        data.put("error", null);
        data.put("jd_status", "OK");
        data.put("job", "개발");
        data.put("role", "백엔드");
        data.put("portfolio_status", portfolioStatus);
        data.put("portfolio_issue", null);
        return data;
    }

    private void replyDocument(Owner owner, String posting, JsonNode request, Map<String, Object> fields) {
        Map<String, Object> data = new HashMap<>(fields);
        data.put("applicant_id", applicantId(owner));
        data.put("posting_public_id", posting);
        data.put("jd_version", request.at("/data/jd_version").asInt());
        data.put("submission_version", request.at("/data/submission_version").asInt());
        var envelope = EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, data,
                UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED), envelope);
    }

    private void awaitDocumentStatus(String posting, int jdVersion, int submissionVersion, String status) {
        await().atMost(Duration.ofSeconds(10)).until(() -> status.equals(jdbc.queryForObject(
                "select status from posting_document_analyses where job_posting_id = ? and jd_version = ? "
                        + "and submission_version = ?", String.class, postingId(posting), jdVersion, submissionVersion)));
    }

    private void insertPortfolioRow(String posting) {
        jdbc.update("""
                insert into application_portfolios
                    (public_id, job_posting_id, title, file_name, file_size, file_key, create_time)
                select ?, job_posting_id, '포트폴리오', 'seed.pdf', 10, 'portfolios/seed.pdf', now()
                from applicant_job_postings where public_id = ?
                """, UUID.randomUUID().toString(), posting);
    }

    // ===================== AI 큐 =====================

    /** AI 큐에서 받은 요청을 공고별로 모은다. 테스트마다 공고가 달라 섞이지 않는다. */
    private final Map<String, List<JsonNode>> aiRequests = new HashMap<>();

    private void drainAiQueue(long firstWaitMillis) {
        long wait = firstWaitMillis;
        Message message;
        while ((message = rabbit.receive(rabbitProperties.aiQueue(), wait)) != null) {
            JsonNode body = readTree(message.getBody());
            assertThat(message.getMessageProperties().getReceivedRoutingKey())
                    .isEqualTo(EventRoutingKeys.from(EventType.valueOf(body.path("event_type").asText())));
            aiRequests.computeIfAbsent(body.at("/data/posting_public_id").asText(), key -> new ArrayList<>()).add(body);
            wait = 100;
        }
    }

    private List<JsonNode> requestsOf(String posting, EventType type) {
        return aiRequests.getOrDefault(posting, List.of()).stream()
                .filter(body -> body.path("event_type").asText().equals(type.name()))
                .toList();
    }

    /** 요청이 count건 올 때까지 기다린 뒤 잠시 더 받아 count건보다 많지 않은지 확인한다. */
    private List<JsonNode> expectRequests(String posting, EventType type, int count) {
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            drainAiQueue(200);
            return requestsOf(posting, type).size() >= count;
        });
        drainAiQueue(500);
        List<JsonNode> found = requestsOf(posting, type);
        assertThat(found).as("%s %s", posting, type).hasSize(count);
        Set<String> eventIds = new HashSet<>();
        found.forEach(body -> assertThat(eventIds.add(body.path("event_id").asText())).isTrue());
        return found;
    }

    private JsonNode jdRequest(String posting, int order) {
        return expectRequests(posting, JD_REQUESTED, order).get(order - 1);
    }

    private JsonNode documentRequest(String posting, int jdVersion, int submissionVersion) {
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            drainAiQueue(200);
            return !documentRequestsOf(posting, jdVersion, submissionVersion).isEmpty();
        });
        drainAiQueue(300);
        List<JsonNode> found = documentRequestsOf(posting, jdVersion, submissionVersion);
        return found.get(found.size() - 1);
    }

    private List<JsonNode> documentRequestsOf(String posting, int jdVersion, int submissionVersion) {
        return requestsOf(posting, DOCUMENT_REQUESTED).stream()
                .filter(body -> body.at("/data/jd_version").asInt() == jdVersion
                        && body.at("/data/submission_version").asInt() == submissionVersion)
                .toList();
    }

    private JsonNode readTree(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ===================== DB =====================

    private Long postingId(String posting) {
        return jdbc.queryForObject("select job_posting_id from applicant_job_postings where public_id = ?",
                Long.class, posting);
    }

    private Long applicantId(Owner owner) {
        return applicants.findByPublicId(owner.publicId()).orElseThrow().getApplicantId();
    }

    private int count(String table, String posting) {
        return jdbc.queryForObject("select count(*) from " + table + " where job_posting_id = ?",
                Integer.class, postingId(posting));
    }

    /** 스파이는 트랜잭션 프록시 뒤에 있다. 프록시로 스텁하면 MANDATORY 검사에 걸리므로 대상 스파이에 직접 스텁한다. */
    private PostingAnalysisAttemptService spyTarget() {
        return org.springframework.test.util.AopTestUtils.getUltimateTargetObject(attemptService);
    }

    /** 분석 입력·시도·제출본의 상태와 행 수. */
    private Map<String, Object> analysisRows(String posting) {
        Long id = postingId(posting);
        Map<String, Object> rows = new HashMap<>();
        rows.put("jd", jdbc.queryForList("select jd_version, event_id, status, error_code from posting_jd_analyses "
                + "where job_posting_id = ? order by jd_version", id));
        rows.put("document", jdbc.queryForList("select jd_version, submission_version, event_id, status, error_code "
                + "from posting_document_analyses where job_posting_id = ? order by jd_version, submission_version", id));
        rows.put("attempts", jdbc.queryForList("select stage, event_id, status, submission_version "
                + "from posting_analysis_attempts where job_posting_id = ? order by attempt_id", id));
        rows.put("submissions", count("posting_document_submissions", posting));
        return rows;
    }

    /** 공고 입력값, 공고별 이력서·자격증·자기소개서·포트폴리오와 분석 행. */
    private Map<String, Object> documentRows(String posting) {
        Long id = postingId(posting);
        Map<String, Object> rows = analysisRows(posting);
        rows.put("posting", jdbc.queryForMap("select company_name, position_name, description, url, jd_version "
                + "from applicant_job_postings where job_posting_id = ?", id));
        rows.put("resumes", jdbc.queryForList("select resume_id from resumes where job_posting_id = ?", id));
        rows.put("certificates", jdbc.queryForList("""
                select c.certificate_id, c.certificate_name, c.acquisition_date::text as acquisition_date
                from certificates c join resumes r on r.resume_id = c.resume_id
                where r.job_posting_id = ? order by c.certificate_id
                """, id));
        rows.put("essay", jdbc.queryForList("select draft_items::text as draft, final_items::text as final_items "
                + "from applicant_job_posting_essays where job_posting_id = ?", id));
        rows.put("portfolio", jdbc.queryForList("select public_id, title, file_name, file_size, file_key "
                + "from application_portfolios where job_posting_id = ?", id));
        return rows;
    }

    private List<Map<String, Object>> attempts(String posting) {
        return jdbc.queryForList("select stage, submission_version from posting_analysis_attempts "
                + "where job_posting_id = ? order by attempt_id", postingId(posting));
    }

    private long firstCertificateId(Owner owner, String posting) {
        return http.exchange(POSTINGS + "/" + posting + "/resume", HttpMethod.GET, new HttpEntity<>(owner.auth()),
                JsonNode.class).getBody().at("/data/certificates/0/certificateId").asLong();
    }

    // ===================== 서류 작성 =====================

    private record Owner(String publicId, HttpHeaders auth) {
    }

    private Owner owner() {
        String publicId = applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build())
                .getPublicId();
        return new Owner(publicId, auth(publicId));
    }

    /** 이력서(자격증)와 최종 자기소개서를 갖춘 공고. pdfName이 있으면 PDF도 첨부한다. */
    private String readyPosting(Owner owner, String pdfName) {
        String posting = createPosting(owner.auth(), "회사 A");
        createEmptyResume(owner.auth(), posting);
        assertThat(addCertificate(owner.auth(), posting, "정보처리기사").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(saveFinalEssay(owner.auth(), posting, "최종 답변").getStatusCode()).isEqualTo(HttpStatus.OK);
        if (pdfName != null) {
            assertThat(writePortfolio(owner.auth(), HttpMethod.POST, posting, "포트폴리오", pdfName).getStatusCode())
                    .isEqualTo(HttpStatus.CREATED);
        }
        return posting;
    }

    private String createPosting(HttpHeaders auth, String company) {
        ResponseEntity<JsonNode> response = post(auth, POSTINGS,
                "{\"companyName\":\"" + company + "\",\"positionName\":\"백엔드\",\"description\":\"공고 내용\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private void createEmptyResume(HttpHeaders auth, String posting) {
        assertThat(post(auth, POSTINGS + "/" + posting + "/resume", "{\"source\":\"EMPTY\"}").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    private ResponseEntity<JsonNode> addCertificate(HttpHeaders auth, String posting, String name) {
        return post(auth, POSTINGS + "/" + posting + "/resume/certificates",
                "{\"certificateName\":\"" + name + "\",\"acquisitionDate\":\"2024-05-01\"}");
    }

    private ResponseEntity<JsonNode> updateCertificate(HttpHeaders auth, String posting, long certificateId) {
        return http.exchange(POSTINGS + "/" + posting + "/resume/certificates/" + certificateId, HttpMethod.PATCH,
                new HttpEntity<>("{\"certificateName\":\"SQLP\",\"acquisitionDate\":\"2024-06-01\"}", json(auth)),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> deleteCertificate(HttpHeaders auth, String posting, long certificateId) {
        return http.exchange(POSTINGS + "/" + posting + "/resume/certificates/" + certificateId, HttpMethod.DELETE,
                new HttpEntity<>(auth), JsonNode.class);
    }

    private ResponseEntity<JsonNode> saveDraftEssay(HttpHeaders auth, String posting) {
        return put(auth, posting + "/essay/draft", "{\"items\":[{\"question\":\"Q\",\"answer\":\"초안\"}]}");
    }

    private ResponseEntity<JsonNode> saveFinalEssay(HttpHeaders auth, String posting, String answer) {
        return put(auth, posting + "/essay", "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"" + answer + "\"}]}");
    }

    private ResponseEntity<JsonNode> submit(HttpHeaders auth, String posting) {
        return http.exchange(POSTINGS + "/" + posting + "/documents/submit", HttpMethod.POST,
                new HttpEntity<>(auth), JsonNode.class);
    }

    private ResponseEntity<JsonNode> analyze(HttpHeaders auth, String posting) {
        return http.exchange(POSTINGS + "/" + posting + "/analysis", HttpMethod.POST, new HttpEntity<>(auth),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> patchPosting(HttpHeaders auth, String posting, String body) {
        return http.exchange(POSTINGS + "/" + posting, HttpMethod.PATCH, new HttpEntity<>(body, json(auth)),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> writePortfolio(HttpHeaders auth, HttpMethod method, String posting,
                                                    String title, String fileName) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(auth);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        var parts = new LinkedMultiValueMap<String, Object>();
        if (title != null) {
            HttpHeaders json = new HttpHeaders();
            json.setContentType(MediaType.APPLICATION_JSON);
            parts.add("requestDTO", new HttpEntity<>(Map.of("title", title), json));
        }
        if (fileName != null) {
            byte[] data = new byte[64];
            byte[] header = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(header, 0, data, 0, header.length);
            parts.add("portfolio", new ByteArrayResource(data) {
                @Override
                public String getFilename() {
                    return fileName;
                }
            });
        }
        return http.exchange(POSTINGS + "/" + posting + "/portfolio", method, new HttpEntity<>(parts, headers),
                JsonNode.class);
    }

    // ===================== HTTP =====================

    private HttpHeaders bearer(String publicId, UserRole role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, role, 0));
        return headers;
    }

    /** 지원자 토큰과 CSRF 쿠키·헤더. */
    private HttpHeaders auth(String publicId) {
        HttpHeaders headers = bearer(publicId, UserRole.APPLICANT);
        ResponseEntity<JsonNode> response = http.exchange(POSTINGS, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        java.net.HttpCookie csrf = response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> java.net.HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        return headers;
    }

    private HttpHeaders json(HttpHeaders auth) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(auth);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> post(HttpHeaders auth, String path, String body) {
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, json(auth)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> put(HttpHeaders auth, String postingPath, String body) {
        return http.exchange(POSTINGS + "/" + postingPath, HttpMethod.PUT, new HttpEntity<>(body, json(auth)),
                JsonNode.class);
    }

    private JsonNode accepted(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(HttpStatus.ACCEPTED);
        return response.getBody().path("data");
    }

    /** lockCode가 null이면 okStatus로 허용, 아니면 409와 그 errorCode로 거절된다. */
    private void expect(ResponseEntity<JsonNode> response, HttpStatus okStatus, String lockCode) {
        if (lockCode == null) {
            assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(okStatus);
        } else {
            assertError(response, HttpStatus.CONFLICT, lockCode);
        }
    }

    private void assertIncomplete(ResponseEntity<JsonNode> response, String missing) {
        assertError(response, HttpStatus.CONFLICT, "POSTING_DOCUMENTS_INCOMPLETE");
        assertThat(response.getBody().path("message").asText()).endsWith("missing=" + missing);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
