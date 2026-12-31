package com.weiver.jobposting.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.applicant.controller.ApplicationResumeController;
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
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.InterviewReadiness;
import com.weiver.jobposting.service.InterviewReadinessService;
import com.weiver.jobposting.service.PostingDocumentAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import com.weiver.jobposting.service.PostingDocumentSnapshotService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.jobposting.service.PostingAnalysisPublishHelper;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import com.weiver.portfolio.controller.ApplicationPortfolioController;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.net.HttpCookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * 실제 HTTP와 PostgreSQL 15·RabbitMQ 4.2 컨테이너로 공고별 분석 진행 상태·면접 가능 여부 조회(#260)를 검증한다.
 * 공고마다 JD·서류 분석은 각각 최초 성공 1회만 인정한다.
 *
 * <p>AI 응답은 테스트가 브로커에 보내는 <b>시험용</b>이다. AI 큐에서 JD·서류 분석 요청을 꺼내 그 event_id로 완료 이벤트를
 * domain.events 익스체인지에 보내고, 실제 {@link DomainEventListener}가 받아 처리한다. S3는 메모리 대역이다.
 */
@SpringBootTest(classes = PostingDocumentAnalysisHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/posting-document-analysis-http-test.yaml",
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
                "jwt.secret=posting-document-analysis-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class PostingDocumentAnalysisHttpTest {

    private static final String POSTINGS = "/api/job-postings";
    private static final EventType JD_REQUESTED = EventType.POSTING_JD_ANALYSIS_REQUESTED;
    private static final EventType DOCUMENT_REQUESTED = EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED;
    /** 응답에 있어야 하는 키 전부. 결과 원문·내부 ID는 없어야 한다. */
    private static final List<String> RESPONSE_KEYS = List.of("postingPublicId", "analysisStatus", "retryable",
            "interviewAvailable", "guidance");

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties(RabbitMqProperties.class)
    @Import({PostingAnalysisPublishHelper.class, ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class, ApplicantProvider.class,
            PostingDocumentSubmissionController.class, PostingDocumentSubmissionService.class,
            PostingAnalysisRequestController.class, PostingAnalysisRequestService.class,
            PostingDocumentSnapshotService.class, PostingDocumentAnalysisRequestService.class,
            PostingJdAnalysisService.class, PostingJdAnalysisCompletedHandler.class,
            PostingDocumentAnalysisController.class, InterviewReadinessService.class,
            PostingDocumentAnalysisResultService.class, PostingDocumentAnalysisCompletedHandler.class,
            RabbitTopologyConfig.class, RabbitMessageConfig.class, DomainEventPublisher.class,
            DomainEventListener.class, DomainEventDispatcher.class, EventEnvelopeValidator.class,
            ApplicationResumeController.class, ResumeService.class, ResumeItemService.class,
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

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private ApplicantRepository applicants;
    @Autowired
    private ApplicantJobPostingRepository postingRepository;
    @Autowired
    private ApplicantJobPostingService postingService;
    @Autowired
    private PostingDocumentSubmissionRepository submissions;
    @Autowired
    private InterviewReadinessService readinessService;
    @Autowired
    private InterviewSessionRepository sessions;
    @Autowired
    private DetailAnalysisReportRepository reports;
    @Autowired
    private JwtTokenProvider tokens;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private RabbitTemplate rabbit;
    @Autowired
    private RabbitMqProperties rabbitProperties;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private BlacklistTokenRepository blacklist;
    @MockitoBean
    private TokenVersionRepository tokenVersions;
    @MockitoBean
    private S3Service s3;

    /** 대역 S3에 남아 있는 객체 키 → 원본 파일명. */
    private final Map<String, String> files = new ConcurrentHashMap<>();

    @BeforeEach
    void configureStorageDouble() {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        when(s3.privateUpload(any(), anyString(), eq(MediaType.APPLICATION_PDF_VALUE))).thenAnswer(invocation -> {
            MultipartFile file = invocation.getArgument(0);
            String key = "portfolios/" + UUID.randomUUID() + ".pdf";
            files.put(key, file.getOriginalFilename());
            return key;
        });
        when(s3.resolveObjectLocation(anyString())).thenAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        doAnswer(invocation -> {
            files.remove(invocation.getArgument(0, String.class));
            return null;
        }).when(s3).deleteFileQuietly(anyString());
    }

    // ===================== a) 전체 흐름 =====================

    @Test
    @DisplayName("a. 등록→서류 작성→분석하기→JD 완료→서류 분석 자동 연결·완료까지 단계마다 조회 상태가 바뀌고 마지막에 면접 가능하다")
    void fullFlow() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");

        // #265: 등록은 JD 분석을 요청하지 않는다.
        assertState(state(owner, posting), "NOT_STARTED", false, "ANALYSIS_NOT_STARTED", false);

        writeDocuments(owner, posting, "a.pdf");
        assertThat(accepted(submit(owner.auth(), posting)).path("analysisStatus").asText()).isEqualTo("NOT_REQUESTED");
        assertState(state(owner, posting), "NOT_STARTED", false, "ANALYSIS_NOT_STARTED", false);
        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("JD");
        assertState(state(owner, posting), "JD_ANALYZING", false, "ANALYSIS_IN_PROGRESS", false);

        replyJdSuccess(jdRequest(posting, 1), owner, posting, "OK");
        awaitJdStatus(owner, posting, "OK");
        JsonNode request = documentRequest(posting, 1, 1);
        assertThat(request.path("event_id").asText()).isNotBlank();
        assertState(state(owner, posting), "DOCUMENT_ANALYZING", false, "ANALYSIS_IN_PROGRESS", false);

        replyDocument(request, owner, posting, success());
        JsonNode completed = awaitStatus(owner, posting, "COMPLETED");
        assertState(completed, "COMPLETED", true, null, false);
        InterviewReadiness readiness = readinessService.evaluate(owner.publicId(), posting);
        assertThat(readiness.documentAnalysisId()).isNotNull();
        assertThat(readiness.job()).isEqualTo("개발");
        assertThat(readiness.role()).isEqualTo("백엔드");
    }

    // ===================== b) 상태별 =====================

    @Test
    @DisplayName("b. 제출만 하면 NOT_STARTED이고, 분석하기 뒤 JD 회신 전이면 JD_ANALYZING·ANALYSIS_IN_PROGRESS다")
    void waitsForJd() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(submit(owner.auth(), posting));
        assertState(state(owner, posting), "NOT_STARTED", false, "ANALYSIS_NOT_STARTED", false);

        accepted(analyze(owner.auth(), posting));

        assertState(state(owner, posting), "JD_ANALYZING", false, "ANALYSIS_IN_PROGRESS", false);
    }

    @Test
    @DisplayName("b. JD 분석이 실패하면 JD_FAILED·JD_ANALYSIS_FAILED·재시도 가능이다")
    void jdFailure() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));

        replyJd(jdRequest(posting, 1), owner, posting, Map.of("outcome", "FAILED",
                "error", Map.of("stage", "FETCH", "code", "TIMEOUT")));

        JsonNode failed = awaitStatus(owner, posting, "JD_FAILED");
        assertState(failed, "JD_FAILED", false, "JD_ANALYSIS_FAILED", true);
        assertThat(failed.toString()).doesNotContain("FETCH", "TIMEOUT");
    }

    @Test
    @DisplayName("b. 서류 분석이 AI 실패면 S3 오류(unavailable)라도 DOCUMENT_ANALYSIS_FAILED로 안내하고 실패 원문은 내보내지 않는다")
    void documentFailure() {
        Owner owner = owner();
        String posting = analyzingPosting(owner, "OK");

        Map<String, Object> failure = new HashMap<>(success());
        failure.put("outcome", "FAILED");
        failure.put("error", Map.of("stage", "PORTFOLIO_DOWNLOAD", "code", "S3_ACCESS_DENIED"));
        failure.put("job", null);
        failure.put("role", null);
        failure.put("portfolio_status", "unavailable");
        failure.put("portfolio_issue", null);
        replyDocument(documentRequest(posting, 1, 1), owner, posting, failure);

        JsonNode failed = awaitStatus(owner, posting, "DOCUMENT_FAILED");
        assertState(failed, "DOCUMENT_FAILED", false, "DOCUMENT_ANALYSIS_FAILED", true);
        assertThat(failed.toString()).doesNotContain("S3_ACCESS_DENIED", "PORTFOLIO_DOWNLOAD", "unavailable");
    }

    @Test
    @DisplayName("b. JD가 INSUFFICIENT면 JD_FAILED·JD_CONTENT_INSUFFICIENT로 막고 잠금을 풀며, 공고를 고쳐 다시 분석한 OK는 최초 성공으로 인정한다")
    void insufficientJdRecoversAfterPostingEdit() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));

        replyJdSuccess(jdRequest(posting, 1), owner, posting, "INSUFFICIENT");

        assertState(awaitStatus(owner, posting, "JD_FAILED"), "JD_FAILED", false, "JD_CONTENT_INSUFFICIENT", true);
        expectRequests(posting, DOCUMENT_REQUESTED, 0);
        assertThat(addCertificate(owner.auth(), posting, "SQLD").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(patchPosting(owner.auth(), posting, "{\"description\":\"자격요건과 주요업무를 보완한 본문\"}")
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        // 다시 분석하기 전까지 안내가 남는다.
        assertState(state(owner, posting), "JD_FAILED", false, "JD_CONTENT_INSUFFICIENT", true);

        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("JD");
        replyJdSuccess(jdRequest(posting, 2), owner, posting, "OK");
        replyDocument(documentRequest(posting, 2, 2), owner, posting, success());

        assertState(awaitStatus(owner, posting, "COMPLETED"), "COMPLETED", true, null, false);
    }

    @Test
    @DisplayName("b. job이 빠진 성공 회신은 FAILED·RESULT_ACCEPTANCE/JOB_ROLE_UNRESOLVED로 저장되고 AI 원문을 보존하며 면접을 막는다")
    void jobRoleMissing() {
        Owner owner = owner();
        String posting = analyzingPosting(owner, "OK");
        Map<String, Object> data = new HashMap<>(success());
        data.put("job", null);

        replyDocument(documentRequest(posting, 1, 1), owner, posting, data);

        JsonNode blocked = awaitStatus(owner, posting, "DOCUMENT_FAILED");
        assertState(blocked, "DOCUMENT_FAILED", false, "JOB_ROLE_UNRESOLVED", true);
        assertThat(documentRow(posting, 1, 1)).containsEntry("status", "FAILED")
                .containsEntry("error_stage", "RESULT_ACCEPTANCE").containsEntry("error_code", "JOB_ROLE_UNRESOLVED")
                .containsEntry("job", null).containsEntry("role", "백엔드").containsEntry("portfolio_status", "pdf");
        InterviewReadiness readiness = readinessService.evaluate(owner.publicId(), posting);
        assertThat(readiness.available()).isFalse();
        assertThat(readiness.role()).isNull();
        assertThat(readiness.documentAnalysisId()).isNull();
    }

    @Test
    @DisplayName("b. 첨부한 PDF를 쓰지 못한 성공 회신(unavailable+issue)은 PORTFOLIO_NOT_ANALYZED로 막고 portfolio 원문은 내보내지 않는다")
    void pdfNotAnalyzed() {
        Owner owner = owner();
        String posting = analyzingPosting(owner, "OK");
        Map<String, Object> data = new HashMap<>(success());
        data.put("portfolio_status", "unavailable");
        data.put("portfolio_issue", "PDF_ENCRYPTED");

        replyDocument(documentRequest(posting, 1, 1), owner, posting, data);

        JsonNode blocked = awaitStatus(owner, posting, "DOCUMENT_FAILED");
        assertState(blocked, "DOCUMENT_FAILED", false, "PORTFOLIO_NOT_ANALYZED", true);
        assertThat(blocked.toString()).doesNotContain("PDF_ENCRYPTED", "unavailable", "RESULT_ACCEPTANCE");
        assertThat(documentRow(posting, 1, 1)).containsEntry("error_code", "PORTFOLIO_NOT_ANALYZED")
                .containsEntry("portfolio_status", "unavailable").containsEntry("portfolio_issue", "PDF_ENCRYPTED");
    }

    // ===================== c) 공고 수정 =====================

    @Test
    @DisplayName("c. 성공 뒤 공고 수정은 409 POSTING_JD_LOCKED로 거절돼 JD 버전·새 요청 없이 COMPLETED·면접 가능과 최초 결과가 그대로다")
    void postingChangeKeepsFirstSuccess() {
        Owner owner = owner();
        String posting = succeededPosting(owner);
        Long firstId = readinessService.evaluate(owner.publicId(), posting).documentAnalysisId();

        assertError(patchPosting(owner.auth(), posting, "{\"description\":\"바뀐 공고 본문\"}"),
                HttpStatus.CONFLICT, "POSTING_JD_LOCKED");
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_ALREADY_COMPLETED");

        assertThat(currentJdVersion(posting)).isEqualTo(1);
        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertState(state(owner, posting), "COMPLETED", true, null, false);
        assertFirstSuccessKept(owner, posting, firstId);
    }

    // ===================== d) 서류 수정 =====================

    @Test
    @DisplayName("d. 성공 뒤 이력서 항목 추가·수정·삭제와 재제출은 409 POSTING_DOCUMENTS_LOCKED이고 COMPLETED·면접 가능과 최초 결과가 유지된다")
    void resumeItemChanges() {
        Owner owner = owner();
        String posting = succeededPosting(owner);
        Long firstId = readinessService.evaluate(owner.publicId(), posting).documentAnalysisId();
        long certificateId = exchange(owner.auth(), HttpMethod.GET, POSTINGS + "/" + posting + "/resume", null)
                .getBody().at("/data/certificates/0/certificateId").asLong();

        assertError(addCertificate(owner.auth(), posting, "SQLD"), HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertError(exchange(owner.auth(), HttpMethod.PATCH, POSTINGS + "/" + posting + "/resume/certificates/" + certificateId,
                "{\"certificateName\":\"SQLP\",\"acquisitionDate\":\"2024-06-01\"}"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertError(exchange(owner.auth(), HttpMethod.DELETE, POSTINGS + "/" + posting + "/resume/certificates/" + certificateId,
                null), HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertDocumentsLocked(owner, posting, firstId);
    }

    @Test
    @DisplayName("d. 성공 뒤 자기소개서 임시·최종 저장은 409 POSTING_DOCUMENTS_LOCKED이고 COMPLETED·면접 가능과 최초 결과가 유지된다")
    void essayChanges() {
        Owner owner = owner();
        String posting = succeededPosting(owner);
        Long firstId = readinessService.evaluate(owner.publicId(), posting).documentAnalysisId();

        assertError(put(owner.auth(), posting + "/essay/draft",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"초안만 수정\"}]}"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertError(put(owner.auth(), posting + "/essay",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"수정한 최종 답변\"}]}"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertDocumentsLocked(owner, posting, firstId);
    }

    @Test
    @DisplayName("d. 성공 뒤 포트폴리오 교체·삭제는 409 POSTING_DOCUMENTS_LOCKED이고 올린 새 PDF는 지우며 최초 결과가 유지된다")
    void portfolioChanges() {
        Owner owner = owner();
        String posting = succeededPosting(owner);
        Long firstId = readinessService.evaluate(owner.publicId(), posting).documentAnalysisId();

        assertError(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, null, "b.pdf"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertThat(files).doesNotContainValue("b.pdf").containsValue("a.pdf");
        assertError(exchange(owner.auth(), HttpMethod.DELETE, POSTINGS + "/" + posting + "/portfolio", null),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertThat(files).containsValue("a.pdf");
        assertDocumentsLocked(owner, posting, firstId);
    }

    // ===================== e) 같은 내용 =====================

    @Test
    @DisplayName("e. 같은 내용으로 다시 저장하거나 반복 조회·판정해도 COMPLETED·면접 가능을 유지한다")
    void sameContentKeepsAvailability() {
        Owner owner = owner();
        String posting = succeededPosting(owner);

        // #265: 같은 내용이라도 서류 분석이 끝난 공고의 서류 쓰기는 거절한다.
        assertError(put(owner.auth(), posting + "/essay",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"최종 답변\"}]}"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        for (int i = 0; i < 3; i++) {
            assertState(state(owner, posting), "COMPLETED", true, null, false);
        }
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        for (int i = 0; i < 2; i++) {
            InterviewReadiness locked = transactions.execute(status -> readinessService.evaluate(
                    postingService.requireOwnedPostingForUpdate(owner.publicId(), posting)));
            assertThat(locked.available()).isTrue();
            assertThat(locked.job()).isEqualTo("개발");
            assertThat(locked.role()).isEqualTo("백엔드");
            assertThat(locked.documentAnalysisId()).isNotNull();
            assertThat(readinessService.evaluate(owner.publicId(), posting)).isEqualTo(locked);
        }
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertState(state(owner, posting), "COMPLETED", true, null, false);
    }

    @Test
    @DisplayName("e. 잠긴 공고용 판정은 트랜잭션 밖에서 부르면 IllegalTransactionStateException으로 거부한다")
    void lockedEvaluationRequiresTransaction() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");
        ApplicantJobPosting detached = postingRepository.findById(postingId(posting)).orElseThrow();

        assertThatThrownBy(() -> readinessService.evaluate(detached))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ===================== f) 접근 =====================

    @Test
    @DisplayName("f. 타인 공고·없는 공고는 404 JOB_POSTING_NOT_FOUND, 기업 역할은 403 FORBIDDEN, 토큰 없음은 401 UNAUTHORIZED다")
    void rejectsUnauthorizedAccess() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");

        assertError(analysis(owner().auth(), posting), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(analysis(owner.auth(), UUID.randomUUID().toString()), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(analysis(bearer(UUID.randomUUID().toString(), UserRole.COMPANY), posting),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(analysis(new HttpHeaders(), posting), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    }

    // ===================== g) 공개 응답 =====================

    @Test
    @DisplayName("g. 응답은 ApiResponse 봉투 안에 키 5개뿐이고 버전·job·role·PK·S3 키·error 원문이 없다")
    void exposesOnlyPublicFields() {
        Owner owner = owner();
        String completed = succeededPosting(owner);
        String rejected = analyzingPosting(owner, "OK");
        Map<String, Object> data = new HashMap<>(success());
        data.put("portfolio_status", "unavailable");
        data.put("portfolio_issue", "PDF_ENCRYPTED");
        replyDocument(documentRequest(rejected, 1, 1), owner, rejected, data);
        awaitStatus(owner, rejected, "DOCUMENT_FAILED");
        Long documentAnalysisId = readinessService.evaluate(owner.publicId(), completed).documentAnalysisId();
        String pdfKey = jdbc.queryForObject("select portfolio_file_key from posting_document_submissions "
                + "where job_posting_id = ? and submission_version = 1", String.class, postingId(completed));

        for (String posting : List.of(completed, rejected)) {
            ResponseEntity<JsonNode> response = analysis(owner.auth(), posting);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            List<String> envelope = new ArrayList<>();
            response.getBody().fieldNames().forEachRemaining(envelope::add);
            assertThat(envelope).containsExactlyInAnyOrder("status", "code", "data", "message");
            JsonNode body = response.getBody().path("data");
            assertOnlyPublicKeys(body);
            assertThat(body.toString()).doesNotContain("개발", "백엔드", "pdf", "PDF_ENCRYPTED", "unavailable",
                    "RESULT_ACCEPTANCE", pdfKey, "Version", "documentAnalysisId", "\"job\"", "\"role\"");
            assertThat(body.toString()).doesNotContain(":" + documentAnalysisId + ",", ":" + documentAnalysisId + "}");
        }
    }

    // ===================== h) 보존 =====================

    @Test
    @DisplayName("h. 거절된 재제출·공고 수정·재분석과 늦은 중복 완료 이벤트 뒤에도 제출본, 진행 중 면접 세션, 완료 리포트, 최초 결과가 그대로다")
    void preservesExistingRecords() {
        Owner owner = owner();
        String posting = succeededPosting(owner);
        Long firstId = readinessService.evaluate(owner.publicId(), posting).documentAnalysisId();
        PostingDocumentSubmission first = submissionsOf(posting).get(0);
        Map<String, Object> firstSnapshot = first.getSnapshot();
        String firstHash = first.getContentHash();
        Seeded seeded = seedInterviewRecords(owner, posting);

        assertError(put(owner.auth(), posting + "/essay",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"수정한 최종 답변\"}]}"),
                HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        Map<String, Object> late = new HashMap<>(success());
        late.put("job", "기획");
        replyDocument(documentRequest(posting, 1, 1), owner, posting, late);
        awaitRepliesProcessed();
        assertError(patchPosting(owner.auth(), posting, "{\"description\":\"바뀐 공고 본문\"}"),
                HttpStatus.CONFLICT, "POSTING_JD_LOCKED");
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_ALREADY_COMPLETED");
        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);

        assertState(state(owner, posting), "COMPLETED", true, null, false);
        assertFirstSuccessKept(owner, posting, firstId);
        assertThat(submissionsOf(posting)).hasSize(1);
        PostingDocumentSubmission keptFirst = submissionsOf(posting).get(0);
        assertThat(keptFirst.getSubmissionVersion()).isEqualTo(1);
        assertThat(keptFirst.getSnapshot()).isEqualTo(firstSnapshot);
        assertThat(keptFirst.getContentHash()).isEqualTo(firstHash);
        assertThat(jdbc.queryForMap("select session_status, job_posting_id from interview_sessions where interview_id = ?",
                seeded.activeSessionId())).containsEntry("session_status", "QUESTION_READY")
                .containsEntry("job_posting_id", postingId(posting));
        assertThat(jdbc.queryForMap("select session_status, job_posting_id from interview_sessions where interview_id = ?",
                seeded.reportedSessionId())).containsEntry("session_status", "REPORT_COMPLETED")
                .containsEntry("job_posting_id", postingId(posting));
        assertThat(jdbc.queryForObject("select count(*) from detail_analysis_reports where report_id = ? "
                        + "and interview_session_id = (select interview_session_id from interview_sessions where interview_id = ?)",
                Integer.class, seeded.reportId(), seeded.reportedSessionId())).isEqualTo(1);
    }

    // ===================== i) 조회는 부작용 없음 =====================

    @Test
    @DisplayName("i. 조회는 제출본·요청 행을 만들지 않고 AI 큐에 이벤트를 보내지 않는다")
    void readHasNoSideEffects() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        expectRequests(posting, JD_REQUESTED, 0);
        for (int i = 0; i < 3; i++) {
            assertState(state(owner, posting), "NOT_STARTED", false, "ANALYSIS_NOT_STARTED", false);
        }
        assertThat(submissionsOf(posting)).isEmpty();

        accepted(analyze(owner.auth(), posting));
        for (int i = 0; i < 3; i++) {
            assertState(state(owner, posting), "JD_ANALYZING", false, "ANALYSIS_IN_PROGRESS", false);
        }
        replyJdSuccess(jdRequest(posting, 1), owner, posting, "OK");
        documentRequest(posting, 1, 1);
        for (int i = 0; i < 3; i++) {
            state(owner, posting);
        }

        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(analysisCount(posting)).isEqualTo(1);
        assertThat(submissionsOf(posting)).hasSize(1);
    }

    // ===================== 판정 보조 =====================

    /**
     * 서류 쓰기가 거절된 뒤에도 COMPLETED·면접 가능이고, 재제출도 409 POSTING_DOCUMENTS_LOCKED라 새 제출본과 서류 요청이
     * 생기지 않으며 최초 결과가 그대로다(#265 편집 잠금).
     */
    private void assertDocumentsLocked(Owner owner, String posting, Long firstId) {
        assertState(state(owner, posting), "COMPLETED", true, null, false);
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_DOCUMENTS_LOCKED");
        assertThat(submissionsOf(posting)).hasSize(1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(analysisCount(posting)).isEqualTo(1);
        assertState(state(owner, posting), "COMPLETED", true, null, false);
        assertFirstSuccessKept(owner, posting, firstId);
    }

    /** 면접 판정이 처음 성공한 행(ID·job·role)을 그대로 가리킨다. */
    private void assertFirstSuccessKept(Owner owner, String posting, Long firstId) {
        InterviewReadiness readiness = readinessService.evaluate(owner.publicId(), posting);
        assertThat(readiness.available()).isTrue();
        assertThat(readiness.documentAnalysisId()).isEqualTo(firstId);
        assertThat(readiness.job()).isEqualTo("개발");
        assertThat(readiness.role()).isEqualTo("백엔드");
        assertThat(jdbc.queryForObject("select count(*) from posting_document_analyses where job_posting_id = ? "
                + "and status = 'SUCCEEDED'", Integer.class, postingId(posting))).isEqualTo(1);
    }

    private static void assertState(JsonNode data, String status, boolean available, String guidance,
                                    boolean retryable) {
        assertThat(data.path("analysisStatus").asText()).as(data.toString()).isEqualTo(status);
        assertThat(data.path("interviewAvailable").asBoolean()).as(data.toString()).isEqualTo(available);
        assertThat(data.path("retryable").asBoolean()).as(data.toString()).isEqualTo(retryable);
        if (guidance == null) {
            assertThat(data.path("guidance").isNull()).as(data.toString()).isTrue();
        } else {
            assertThat(data.path("guidance").asText()).as(data.toString()).isEqualTo(guidance);
        }
    }

    /** 응답 키는 공개 계약의 5개뿐이고 결과 원문·버전·내부 ID 키는 없다. */
    private static void assertOnlyPublicKeys(JsonNode data) {
        List<String> keys = new ArrayList<>();
        data.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).containsExactlyElementsOf(RESPONSE_KEYS);
        assertThat(keys).doesNotContain("documentAnalysisId", "job", "role", "jdVersion", "submissionVersion",
                "jdStatus", "portfolioStatus", "portfolioIssue", "finishedAt", "error", "eventId");
    }

    private JsonNode state(Owner owner, String posting) {
        ResponseEntity<JsonNode> response = analysis(owner.auth(), posting);
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(HttpStatus.OK);
        JsonNode data = response.getBody().path("data");
        assertOnlyPublicKeys(data);
        assertThat(data.path("postingPublicId").asText()).isEqualTo(posting);
        return data;
    }

    private JsonNode awaitStatus(Owner owner, String posting, String status) {
        await().atMost(Duration.ofSeconds(10))
                .until(() -> state(owner, posting).path("analysisStatus").asText().equals(status));
        return state(owner, posting);
    }

    /**
     * 앞서 보낸 회신이 모두 처리됐는지 확인한다. 무시되는 회신은 DB를 바꾸지 않으므로, 형식이 틀린 완료 이벤트를 뒤이어 보내
     * DLQ에 도착할 때까지 기다린다. 리스너는 한 소비자라 큐 순서대로 처리한다.
     */
    private void awaitRepliesProcessed() {
        String eventId = UUID.randomUUID().toString();
        var envelope = EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED,
                Map.of("applicant_id", "not-a-number"), eventId, UUID.randomUUID().toString());
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED), envelope);
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            Message message;
            while ((message = rabbit.receive(rabbitProperties.springDlq(), 200)) != null) {
                if (eventId.equals(readTree(message.getBody()).path("event_id").asText())) {
                    return true;
                }
            }
            return false;
        });
    }

    private Map<String, Object> documentRow(String posting, int jdVersion, int submissionVersion) {
        return jdbc.queryForMap("select status, error_stage, error_code, job, role, portfolio_status, portfolio_issue "
                        + "from posting_document_analyses where job_posting_id = ? and jd_version = ? "
                        + "and submission_version = ?",
                postingId(posting), jdVersion, submissionVersion);
    }

    private void awaitJdStatus(Owner owner, String posting, String jdStatus) {
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                select count(*) from posting_jd_analyses j join applicant_job_postings p on p.job_posting_id = j.job_posting_id
                where p.public_id = ? and j.jd_version = p.jd_version and j.status = 'SUCCEEDED' and j.jd_status = ?
                """, Integer.class, posting, jdStatus) == 1);
    }

    private ResponseEntity<JsonNode> analysis(HttpHeaders auth, String posting) {
        return http.exchange(POSTINGS + "/" + posting + "/documents/analysis", HttpMethod.GET, new HttpEntity<>(auth),
                JsonNode.class);
    }

    // ===================== 준비된 공고 =====================

    /** 서류를 모두 갖추고 분석하기로 JD를 요청한 뒤 JD 성공으로 (1,1) 서류 분석이 자동 요청된 공고. */
    private String analyzingPosting(Owner owner, String jdStatus) {
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        replyJdSuccess(jdRequest(posting, 1), owner, posting, jdStatus);
        awaitJdStatus(owner, posting, jdStatus);
        return posting;
    }

    /** (1,1) 서류 분석이 성공해 면접 가능한 공고. */
    private String succeededPosting(Owner owner) {
        String posting = analyzingPosting(owner, "OK");
        replyDocument(documentRequest(posting, 1, 1), owner, posting, success());
        assertState(awaitStatus(owner, posting, "COMPLETED"), "COMPLETED", true, null, false);
        return posting;
    }

    private record Seeded(Long activeSessionId, Long reportedSessionId, Long reportId) {
    }

    /** 진행 중 면접 세션과 리포트까지 끝난 세션·상세 리포트를 공고에 연결해 만든다. 엔티티 빌더로 저장한다. */
    private Seeded seedInterviewRecords(Owner owner, String posting) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Applicant applicant = applicants.findByPublicId(owner.publicId()).orElseThrow();
            ApplicantJobPosting jobPosting = postingRepository.findById(postingId(posting)).orElseThrow();
            InterviewSession active = sessions.save(InterviewSession.builder().applicant(applicant)
                    .jobPosting(jobPosting).quarter("2026Q4").sessionStatus(InterviewSessionStatus.QUESTION_READY).build());
            InterviewSession reported = sessions.save(InterviewSession.builder().applicant(applicant)
                    .jobPosting(jobPosting).quarter("2026Q4").sessionStatus(InterviewSessionStatus.REPORT_COMPLETED).build());
            DetailAnalysisReport report = reports.save(DetailAnalysisReport.builder().applicant(applicant)
                    .interviewSession(reported).skillAnalysis(Map.of("status", "complete")).build());
            return new Seeded(active.getInterviewId(), reported.getInterviewId(), report.getReportId());
        });
    }

    // ===================== AI 큐와 시험용 AI 응답 =====================

    /** AI 큐에서 받은 요청을 공고별로 모은다. 테스트마다 공고가 달라 섞이지 않는다. */
    private final Map<String, List<JsonNode>> aiRequests = new HashMap<>();

    private void drainAiQueue(long firstWaitMillis) {
        long wait = firstWaitMillis;
        Message message;
        while ((message = rabbit.receive(rabbitProperties.aiQueue(), wait)) != null) {
            JsonNode body = readTree(message.getBody());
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
        return found;
    }

    private JsonNode jdRequest(String posting, int order) {
        return expectRequests(posting, JD_REQUESTED, order).get(order - 1);
    }

    private JsonNode documentRequest(String posting, int jdVersion, int submissionVersion) {
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            drainAiQueue(200);
            return documentRequestsOf(posting, jdVersion, submissionVersion).size() == 1;
        });
        List<JsonNode> found = documentRequestsOf(posting, jdVersion, submissionVersion);
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private List<JsonNode> documentRequestsOf(String posting, int jdVersion, int submissionVersion) {
        return requestsOf(posting, DOCUMENT_REQUESTED).stream()
                .filter(body -> body.at("/data/jd_version").asInt() == jdVersion
                        && body.at("/data/submission_version").asInt() == submissionVersion)
                .toList();
    }

    private void replyJdSuccess(JsonNode request, Owner owner, String posting, String jdStatus) {
        Map<String, Object> data = new HashMap<>();
        data.put("outcome", "SUCCEEDED");
        data.put("jd_status", jdStatus);
        if ("OK".equals(jdStatus)) {
            data.put("job", "개발");
            data.put("role", "백엔드");
        }
        replyJd(request, owner, posting, data);
    }

    private void replyJd(JsonNode request, Owner owner, String posting, Map<String, Object> fields) {
        Map<String, Object> data = new HashMap<>(fields);
        data.put("applicant_id", applicantId(owner));
        data.put("posting_public_id", posting);
        data.put("jd_version", request.at("/data/jd_version").isMissingNode()
                ? currentJdVersion(posting) : request.at("/data/jd_version").asInt());
        send(EventType.POSTING_JD_ANALYSIS_COMPLETED, request, data);
    }

    /** 시험용 서류 분석 성공 회신의 결과 필드. */
    private static Map<String, Object> success() {
        Map<String, Object> data = new HashMap<>();
        data.put("outcome", "SUCCEEDED");
        data.put("error", null);
        data.put("jd_status", "OK");
        data.put("job", "개발");
        data.put("role", "백엔드");
        data.put("portfolio_status", "pdf");
        data.put("portfolio_issue", null);
        return data;
    }

    private void replyDocument(JsonNode request, Owner owner, String posting, Map<String, Object> fields) {
        Map<String, Object> data = new HashMap<>(fields);
        data.put("applicant_id", applicantId(owner));
        data.put("posting_public_id", posting);
        data.put("jd_version", request.at("/data/jd_version").asInt());
        data.put("submission_version", request.at("/data/submission_version").asInt());
        send(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, request, data);
    }

    private void send(EventType type, JsonNode request, Map<String, Object> data) {
        var envelope = EventEnvelope.result(type, data, UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(), EventRoutingKeys.from(type), envelope);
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

    private int currentJdVersion(String posting) {
        return jdbc.queryForObject("select jd_version from applicant_job_postings where public_id = ?",
                Integer.class, posting);
    }

    private Long applicantId(Owner owner) {
        return applicants.findByPublicId(owner.publicId()).orElseThrow().getApplicantId();
    }

    private int analysisCount(String posting) {
        return jdbc.queryForObject("select count(*) from posting_document_analyses where job_posting_id = ?",
                Integer.class, postingId(posting));
    }

    private List<PostingDocumentSubmission> submissionsOf(String posting) {
        Long postingId = postingId(posting);
        List<Long> ids = jdbc.queryForList(
                "select submission_id from posting_document_submissions where job_posting_id = ? order by submission_version",
                Long.class, postingId);
        return ids.stream().map(id -> submissions.findById(id).orElseThrow()).toList();
    }

    // ===================== 서류 작성 =====================

    private record Owner(String publicId, HttpHeaders auth) {
    }

    private Owner owner() {
        String publicId = applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build())
                .getPublicId();
        return new Owner(publicId, auth(publicId));
    }

    /** 이력서(자격증·경력), 자기소개서 최종본, PDF를 갖춘 공고. */
    private String completePosting(Owner owner, String pdfName) {
        String posting = createPosting(owner.auth(), "회사 A");
        writeDocuments(owner, posting, pdfName);
        return posting;
    }

    private void writeDocuments(Owner owner, String posting, String pdfName) {
        assertThat(post(owner.auth(), POSTINGS + "/" + posting + "/resume", "{\"source\":\"EMPTY\"}").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(addCertificate(owner.auth(), posting, "정보처리기사").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(post(owner.auth(), POSTINGS + "/" + posting + "/resume/experiences", """
                {"companyName":"예시페이","position":"백엔드 개발자","employmentType":"FULL_TIME","employmentStatus":"EMPLOYED",
                 "startDate":"2023-01","duties":"결제 API 개발"}
                """).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        saveFinalEssay(owner.auth(), posting, "최종 답변");
        assertThat(writePortfolio(owner.auth(), HttpMethod.POST, posting, "포트폴리오", pdfName).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    private String createPosting(HttpHeaders auth, String company) {
        ResponseEntity<JsonNode> response = post(auth, POSTINGS,
                "{\"companyName\":\"" + company + "\",\"positionName\":\"백엔드\",\"description\":\"공고 내용\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private ResponseEntity<JsonNode> addCertificate(HttpHeaders auth, String posting, String name) {
        return post(auth, POSTINGS + "/" + posting + "/resume/certificates",
                "{\"certificateName\":\"" + name + "\",\"acquisitionDate\":\"2024-05-01\"}");
    }

    private void saveFinalEssay(HttpHeaders auth, String posting, String answer) {
        assertThat(put(auth, posting + "/essay",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"" + answer + "\"}]}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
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
        return exchange(auth, HttpMethod.PATCH, POSTINGS + "/" + posting, body);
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
        byte[] data = new byte[64];
        byte[] header = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, data, 0, header.length);
        parts.add("portfolio", new ByteArrayResource(data) {
            @Override
            public String getFilename() {
                return fileName;
            }
        });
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
        HttpCookie csrf = response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        return headers;
    }

    private ResponseEntity<JsonNode> exchange(HttpHeaders auth, HttpMethod method, String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(auth);
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(HttpHeaders auth, String path, String body) {
        return exchange(auth, HttpMethod.POST, path, body);
    }

    private ResponseEntity<JsonNode> put(HttpHeaders auth, String postingPath, String body) {
        return exchange(auth, HttpMethod.PUT, POSTINGS + "/" + postingPath, body);
    }

    private JsonNode accepted(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(HttpStatus.ACCEPTED);
        return response.getBody().path("data");
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
