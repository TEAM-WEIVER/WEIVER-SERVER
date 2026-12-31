package com.weiver.jobposting.controller;

import com.fasterxml.jackson.databind.JsonNode;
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
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.PostingDocumentAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentSnapshotService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.jobposting.service.PostingAnalysisPublishHelper;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.portfolio.controller.ApplicationPortfolioController;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.net.HttpCookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * 실제 HTTP와 PostgreSQL 15·RabbitMQ 4.2 컨테이너로 공고별 서류 최종 제출과 서류 분석 요청을 검증한다.
 * S3는 메모리 대역이고, AI 서버 대신 테스트가 JD 완료 회신을 브로커에 보낸다.
 */
@SpringBootTest(classes = PostingDocumentSubmissionHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/posting-document-submission-http-test.yaml",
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
                "jwt.secret=posting-document-submission-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class PostingDocumentSubmissionHttpTest {

    private static final String POSTINGS = "/api/job-postings";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties(RabbitMqProperties.class)
    @Import({PostingAnalysisPublishHelper.class, PostingAnalysisAttemptService.class, ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, ApplicantProvider.class,
            PostingDocumentSubmissionController.class, PostingDocumentSubmissionService.class,
            PostingDocumentSnapshotService.class, PostingDocumentAnalysisRequestService.class,
            PostingJdAnalysisService.class, PostingJdAnalysisCompletedHandler.class,
            PostingAnalysisRequestController.class, PostingAnalysisRequestService.class,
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
    private PostingAnalysisAttemptService attemptService;
    @Autowired
    private PostingAnalysisAttemptRepository attempts;
    @Autowired
    private TestRestTemplate http;
    @Autowired
    private ApplicantRepository applicants;
    @Autowired
    private JwtTokenProvider tokens;
    @Autowired
    private ApplicantJobPostingService postings;
    @Autowired
    private PostingDocumentSubmissionRepository submissions;
    @Autowired
    private PostingDocumentAnalysisRepository analyses;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private PostingJdAnalysisRepository jdAnalyses;
    @Autowired
    private PostingDocumentSubmissionService submissionService;
    @Autowired
    private PostingJdAnalysisService jdService;
    @Autowired
    private PostingAnalysisRequestService analysisRequests;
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

    @Test
    @DisplayName("JD 재시도 중에는 서류를 고칠 수 없고(409), 제출본이 바뀌어도 고정한 제출본이 아니면 서류를 자동 분석하지 않는다")
    void doesNotReplacePinnedSubmission() {
        Owner owner = owner();
        String posting = completePosting(owner, "first.pdf");
        accepted(analyze(owner.auth(), posting));
        Long applicant = applicantId(owner);
        String first = jdRequest(posting, 1).path("event_id").asText();
        jdService.complete(first, new PostingJdAnalysisCompletedData(applicant, posting, 1,
                PostingJdAnalysisCompletedData.Outcome.FAILED,
                new PostingJdAnalysisCompletedData.Failure("JD_ANALYSIS", "INTERNAL"),
                null, null, null, null, List.of(), List.of(), List.of(), List.of()));
        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("JD");
        String next = jdRequest(posting, 2).path("event_id").asText();
        assertThat(attempts.findByEventId(next).orElseThrow().getSubmissionVersion()).isEqualTo(1);
        // 재시도 중에는 서류 쓰기와 제출이 잠긴다.
        assertError(put(owner.auth(), posting + "/essay",
                "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"다른 답변\"}]}"),
                HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
        // 잠금을 거치지 않은 다른 제출본(버전 2)이 생겨도 고정한 제출본 1이 최신이 아니면 서류를 요청하지 않는다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var locked = postings.requireOwnedPostingForUpdate(owner.publicId(), posting);
            submissions.saveAndFlush(PostingDocumentSubmission.submit(locked, 2, Map.of("essay", List.of()),
                    "f".repeat(64), null, OffsetDateTime.now()));
        });
        jdService.complete(next, new PostingJdAnalysisCompletedData(applicant, posting, 1,
                PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null, PostingJdAnalysis.JdStatus.OK,
                "개발", "백엔드", null, List.of(), List.of(), List.of(), List.of()));
        assertThat(analysisCount(posting)).isZero();
        expectRequests(posting, DOCUMENT_REQUESTED, 0);
    }

    @Test
    @DisplayName("JD 재시도는 제출본을 고정하고 지연 회신을 무시하며 재시도의 성공을 최초 성공으로 인정한다")
    void retriesFailedJdOnce() {
        Owner owner = owner();
        String posting = completePosting(owner, "retry.pdf");
        accepted(analyze(owner.auth(), posting));
        String first = jdRequest(posting, 1).path("event_id").asText();
        Long applicant = applicantId(owner);
        var tx = new TransactionTemplate(transactionManager);
        jdService.complete(first, new PostingJdAnalysisCompletedData(applicant, posting, 1,
                PostingJdAnalysisCompletedData.Outcome.FAILED,
                new PostingJdAnalysisCompletedData.Failure("JD_ANALYSIS", "INTERNAL"),
                null, null, null, null, List.of(), List.of(), List.of(), List.of()));
        assertThat(attempts.findByEventId(first).orElseThrow().getErrorCode()).isEqualTo("INTERNAL");
        // '다시 시도'는 같은 API다. 새 요청 ID로 JD를 다시 요청하고 시도에 제출본 1을 고정한다.
        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("JD");
        String next = jdRequest(posting, 2).path("event_id").asText();
        assertThat(next).isNotEqualTo(first);
        assertThat(attempts.findByEventId(next).orElseThrow().getSubmissionVersion()).isEqualTo(1);
        var success = new PostingJdAnalysisCompletedData(applicant, posting, 1,
                PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null, PostingJdAnalysis.JdStatus.OK,
                "개발", "백엔드", null, List.of(), List.of(), List.of(), List.of());
        jdService.complete(first, success);
        assertThat(analysisCount(posting)).isZero();
        jdService.complete(next, success);
        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.JD)).contains(next);
        var document = documentRequest(posting, 1, 1);
        assertThat(attempts.findByEventId(document.path("event_id").asText()).orElseThrow().getStage())
                .isEqualTo(Stage.DOCUMENT);
        tx.executeWithoutResult(status -> assertThat(attemptService.retryFailed(posting, applicant,
                Stage.JD, UUID.randomUUID().toString(), OffsetDateTime.now())).isEmpty());
    }

    @Test
    @DisplayName("세 서류를 제출본 1로 고정하고 버전·요청 ID·서명 URL 없이 서류만 저장한다")
    void submitsCompleteDocuments() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");

        JsonNode data = accepted(submit(owner.auth(), posting));

        assertThat(data.path("postingPublicId").asText()).isEqualTo(posting);
        assertThat(data.path("submissionVersion").asInt()).isEqualTo(1);
        assertThat(data.path("changed").asBoolean()).isTrue();
        assertThat(data.path("analysisStatus").asText()).isEqualTo("NOT_REQUESTED");
        expectRequests(posting, JD_REQUESTED, 0);
        PostingDocumentSubmission saved = onlySubmission(posting);
        assertThat(saved.getContentHash()).matches("[0-9a-f]{64}");
        assertThat(saved.getSnapshot()).containsOnlyKeys(
                "educations", "experiences", "certifications", "awards", "essay", "portfolio");
        assertThat(saved.getSnapshot().get("certifications")).isEqualTo(List.of("정보처리기사"));
        assertThat(saved.getSnapshot().get("essay")).isEqualTo(List.of(Map.of("question", "지원 동기", "answer", "최종 답변")));
        @SuppressWarnings("unchecked")
        Map<String, Object> experience = ((List<Map<String, Object>>) saved.getSnapshot().get("experiences")).get(0);
        assertThat(experience).containsEntry("experience_name", "예시페이").containsEntry("start_date", "2023-01-01")
                .containsEntry("end_date", null);
        @SuppressWarnings("unchecked")
        Map<String, Object> file = (Map<String, Object>) ((Map<String, Object>) saved.getSnapshot().get("portfolio")).get("file");
        assertThat(file).containsEntry("bucket", "test-private").containsEntry("file_name", "a.pdf")
                .containsEntry("version_id", null);
        assertThat(saved.getPortfolioFileKey()).isEqualTo(file.get("key"));
    }

    @Test
    @DisplayName("빠진 필수 서류(이력서·최종 자기소개서)를 한 번에 409로 알리고, PDF는 선택이라 없어도 portfolio=null로 제출된다")
    void rejectsIncompleteDocuments() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");

        assertIncomplete(submit(owner.auth(), posting), "RESUME,ESSAY_FINAL");
        createResume(owner.auth(), posting);
        put(owner.auth(), posting + "/essay/draft", "{\"items\":[{\"question\":\"Q\",\"answer\":\"초안\"}]}");
        assertIncomplete(submit(owner.auth(), posting), "ESSAY_FINAL");
        assertThat(submissionsOf(posting)).isEmpty();
        saveFinalEssay(owner.auth(), posting, "최종 답변");

        JsonNode data = accepted(submit(owner.auth(), posting));
        assertThat(data.path("submissionVersion").asInt()).isEqualTo(1);
        PostingDocumentSubmission saved = onlySubmission(posting);
        assertThat(saved.getSnapshot()).containsEntry("portfolio", null);
        assertThat(saved.getPortfolioFileKey()).isNull();
    }

    @Test
    @DisplayName("다른 사용자와 없는 공고는 공고 존재를 드러내지 않는 404로 거부한다")
    void hidesOtherOwnersPostings() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        Owner other = owner();

        assertError(submit(other.auth(), posting), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(submit(owner.auth(), UUID.randomUUID().toString()), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(submit(auth(owner.publicId(), UserRole.COMPANY), posting), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertThat(submissionsOf(posting)).isEmpty();
    }

    @Test
    @DisplayName("서류가 같으면 같은 버전을 돌려주고, 서류를 고치면 다음 버전을 만들며 이전 제출본은 보존한다")
    void versionsOnlyChangedDocuments() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(submit(owner.auth(), posting));
        Map<String, Object> firstSnapshot = onlySubmission(posting).getSnapshot();

        put(owner.auth(), posting + "/essay/draft", "{\"items\":[{\"question\":\"Q\",\"answer\":\"초안만 수정\"}]}");
        JsonNode unchanged = accepted(submit(owner.auth(), posting));
        assertThat(unchanged.path("submissionVersion").asInt()).isEqualTo(1);
        assertThat(unchanged.path("changed").asBoolean()).isFalse();

        saveFinalEssay(owner.auth(), posting, "고친 최종 답변");
        JsonNode changed = accepted(submit(owner.auth(), posting));
        assertThat(changed.path("submissionVersion").asInt()).isEqualTo(2);
        assertThat(changed.path("changed").asBoolean()).isTrue();

        List<PostingDocumentSubmission> all = submissionsOf(posting);
        assertThat(all).extracting(PostingDocumentSubmission::getSubmissionVersion).containsExactly(1, 2);
        assertThat(all.get(0).getSnapshot()).isEqualTo(firstSnapshot);
        assertThat(all.get(0).getContentHash()).isNotEqualTo(all.get(1).getContentHash());
    }

    @Test
    @DisplayName("공고만 수정하면 JD 버전만 오르고 제출 버전은 그대로다")
    void keepsSubmissionVersionIndependentOfJdVersion() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(submit(owner.auth(), posting));

        ResponseEntity<JsonNode> patched = http.exchange(POSTINGS + "/" + posting, HttpMethod.PATCH,
                new HttpEntity<>("{\"description\":\"새 본문\"}", json(owner.auth())), JsonNode.class);
        assertThat(patched.getBody().at("/data/jdVersion").asInt()).isEqualTo(2);

        JsonNode resubmitted = accepted(submit(owner.auth(), posting));
        assertThat(resubmitted.path("submissionVersion").asInt()).isEqualTo(1);
        assertThat(resubmitted.path("changed").asBoolean()).isFalse();
        assertThat(submissionsOf(posting)).hasSize(1);
    }

    @Test
    @DisplayName("같은 사용자의 공고 A·B는 각자 버전 1을 갖고 서로의 서류를 담지 않는다")
    void isolatesPostings() {
        Owner owner = owner();
        String a = completePosting(owner, "a.pdf");
        String b = completePosting(owner, "b.pdf");
        saveFinalEssay(owner.auth(), b, "B 답변");

        assertThat(accepted(submit(owner.auth(), a)).path("submissionVersion").asInt()).isEqualTo(1);
        assertThat(accepted(submit(owner.auth(), b)).path("submissionVersion").asInt()).isEqualTo(1);

        assertThat(onlySubmission(a).getSnapshot().get("essay").toString()).contains("최종 답변").doesNotContain("B 답변");
        assertThat(onlySubmission(b).getSnapshot().get("essay").toString()).contains("B 답변");
        assertThat(files.get(onlySubmission(a).getPortfolioFileKey())).isEqualTo("a.pdf");
        assertThat(files.get(onlySubmission(b).getPortfolioFileKey())).isEqualTo("b.pdf");
    }

    @Test
    @DisplayName("제출한 PDF는 교체·삭제해도 지우지 않고, 제출하지 않은 PDF는 기존처럼 지운다")
    void keepsSubmittedPdf() {
        Owner owner = owner();
        String posting = completePosting(owner, "submitted.pdf");
        accepted(submit(owner.auth(), posting));
        String submittedKey = onlySubmission(posting).getPortfolioFileKey();

        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, null, "draft.pdf").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(files).containsKey(submittedKey);
        String draftKey = keyOf("draft.pdf");

        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, null, "next.pdf").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(files).doesNotContainKey(draftKey);

        accepted(submit(owner.auth(), posting));
        String nextKey = keyOf("next.pdf");
        assertThat(http.exchange(POSTINGS + "/" + posting + "/portfolio", HttpMethod.DELETE,
                new HttpEntity<>(owner.auth()), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(files).containsKeys(submittedKey, nextKey);
    }

    @Test
    @DisplayName("같은 공고의 동시 제출은 제출본 하나만 만들고 둘 다 같은 버전을 받는다")
    void serializesConcurrentSubmissions() throws Exception {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        CyclicBarrier start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ResponseEntity<JsonNode>> first = executor.submit(() -> {
                start.await();
                return submit(owner.auth(), posting);
            });
            Future<ResponseEntity<JsonNode>> second = executor.submit(() -> {
                start.await();
                return submit(owner.auth(), posting);
            });
            JsonNode a = accepted(first.get(20, TimeUnit.SECONDS));
            JsonNode b = accepted(second.get(20, TimeUnit.SECONDS));
            assertThat(List.of(a.path("submissionVersion").asInt(), b.path("submissionVersion").asInt()))
                    .containsOnly(1);
            assertThat(List.of(a.path("changed").asBoolean(), b.path("changed").asBoolean()))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(submissionsOf(posting)).hasSize(1);
    }

    @Test
    @DisplayName("공고별 이력서 항목 쓰기는 공고 행 잠금을 기다려 제출과 섞이지 않는다")
    void resumeItemWriteWaitsForPostingLock() throws Exception {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ResponseEntity<JsonNode>> pending = transactions.execute(status -> {
                postings.requireOwnedPostingForUpdate(owner.publicId(), posting);
                Integer blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                Future<ResponseEntity<JsonNode>> write = executor.submit(() -> addCertificate(owner.auth(), posting, "SQLD"));
                await().atMost(Duration.ofSeconds(8)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        select exists (
                            select 1 from pg_stat_activity
                            where wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))
                        )
                        """, Boolean.class, blocker)));
                assertThat(write.isDone()).isFalse();
                return write;
            });
            assertThat(pending.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        }
    }

    @Test
    @DisplayName("교차 분석 행은 같은 공고의 제출본과 JD 분석에 복합 FK로 연결되고 조합·요청 ID가 유일하다")
    void enforcesAnalysisConstraints() {
        Owner owner = owner();
        String a = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), a));
        completeJd(owner, a, 1, "OK");
        PostingDocumentSubmission submission = onlySubmission(a);
        String eventId = documentRequest(a, 1, 1).path("event_id").asText();

        assertThat(analyses.findByEventId(eventId)).get()
                .extracting(PostingDocumentAnalysis::getSubmissionVersion).isEqualTo(1);
        PostingJdAnalysis jd = jdAnalyses.findCurrent(postingId(a), 1).orElseThrow();
        assertThatThrownBy(() -> analyses.saveAndFlush(
                PostingDocumentAnalysis.request(submission, jd, UUID.randomUUID().toString(), OffsetDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into posting_document_analyses
                    (job_posting_id, jd_version, submission_version, event_id, status, requested_at, create_time)
                values (?, 9, 1, ?, 'REQUESTED', now(), now())
                """, postingId(a), UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_posting_document_analyses_jd_analysis");
        assertThat(foreignKeyColumns("fk_posting_document_analyses_jd_analysis"))
                .containsExactlyInAnyOrder("job_posting_id", "jd_version");
        assertThat(jdbc.queryForObject("select confrelid::regclass::text from pg_constraint where conname = ?",
                String.class, "fk_posting_document_analyses_jd_analysis")).isEqualTo("posting_jd_analyses");
        assertThat(foreignKeyColumns("fk_posting_document_analyses_submission"))
                .containsExactlyInAnyOrder("job_posting_id", "submission_version");

        String b = createPosting(owner.auth(), "회사 B");
        Long postingB = jdbc.queryForObject(
                "select job_posting_id from applicant_job_postings where public_id = ?", Long.class, b);
        // 등록이 더는 JD를 요청하지 않으므로, 제출본 FK만 어기도록 B의 JD 분석 행(버전 1)을 직접 만든다.
        jdbc.update("""
                insert into posting_jd_analyses (job_posting_id, jd_version, event_id, status, requested_at)
                values (?, 1, ?, 'REQUESTED', now())
                """, postingB, UUID.randomUUID().toString());
        assertThatThrownBy(() -> jdbc.update("""
                insert into posting_document_analyses
                    (job_posting_id, jd_version, submission_version, event_id, status, requested_at, create_time)
                values (?, 1, 1, ?, 'REQUESTED', now(), now())
                """, postingB, UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_posting_document_analyses_submission");
    }

    // ===================== 서류 분석 요청(②) =====================

    @Test
    @DisplayName("A. 분석하기 뒤 JD가 성공하면 확정한 제출본 그대로 서류 분석을 요청하고 요청 ID·시각을 저장한다")
    void requestsOnSubmitAfterJd() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        expectRequests(posting, DOCUMENT_REQUESTED, 0);

        completeJd(owner, posting, 1, "OK");

        JsonNode request = documentRequest(posting, 1, 1);
        assertThat(request.path("correlation_id").isNull()).isTrue();
        assertThat(request.at("/data/applicant_id").asLong()).isEqualTo(applicantId(owner));
        assertThat(request.at("/data/portfolio/file/key").asText()).isEqualTo(keyOf("a.pdf"));
        assertSameDocuments(request, onlySubmission(posting));
        PostingDocumentAnalysis analysis = analyses.findByEventId(request.path("event_id").asText()).orElseThrow();
        assertThat(analysis.isRequested()).isTrue();
        assertThat(analysis.getJdVersion()).isEqualTo(1);
        assertThat(analysis.getSubmissionVersion()).isEqualTo(1);
        assertThat(Duration.between(analysis.getRequestedAt(),
                OffsetDateTime.parse(request.path("occurred_at").asText())).abs()).isLessThan(Duration.ofMillis(1));
    }

    @Test
    @DisplayName("B. 서류를 제출만 하면 NOT_REQUESTED이고 아무것도 요청하지 않으며, 분석하기 뒤 JD 성공 처리 안에서 서류를 한 번 요청한다")
    void requestsOnJdSuccessAfterSubmit() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");

        assertThat(accepted(submit(owner.auth(), posting)).path("analysisStatus").asText()).isEqualTo("NOT_REQUESTED");
        expectRequests(posting, JD_REQUESTED, 0);
        expectRequests(posting, DOCUMENT_REQUESTED, 0);
        assertThat(analysisCount(posting)).isZero();

        accepted(analyze(owner.auth(), posting));
        completeJd(owner, posting, 1, "OK");

        JsonNode request = documentRequest(posting, 1, 1);
        assertSameDocuments(request, onlySubmission(posting));
        // 서류 분석 중에는 다시 제출할 수 없다.
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(analysisCount(posting)).isEqualTo(1);
    }

    @Test
    @DisplayName("C. JD 성공 처리와 분석하기가 공고 잠금에서 겹쳐도 분석하기는 409 POSTING_ANALYSIS_IN_PROGRESS이고 서류 요청은 하나다")
    void requestsOnceWhenJdAndSubmitRace() throws Exception {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        JsonNode jdRequest = jdRequest(posting, 1);
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ResponseEntity<JsonNode>> pending = transactions.execute(status -> {
                postings.requireOwnedPostingForUpdate(owner.publicId(), posting);
                replyJd(jdRequest, owner, posting, "OK", null);
                Future<ResponseEntity<JsonNode>> requested = executor.submit(() -> analyze(owner.auth(), posting));
                // JD 완료 리스너와 분석하기 요청이 모두 공고 행 잠금을 기다릴 때 잠금을 푼다.
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select count(*) from pg_stat_activity
                        where datname = current_database() and wait_event_type = 'Lock'
                          and cardinality(pg_blocking_pids(pid)) > 0
                        """, Integer.class) >= 2);
                return requested;
            });
            // 어느 쪽이 먼저 잠금을 잡아도 JD 또는 서류 분석이 진행 중이다.
            assertError(pending.get(15, TimeUnit.SECONDS), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> jdAnalyses.findCurrent(postingId(posting), 1).isPresent());

        documentRequest(posting, 1, 1);
        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(analysisCount(posting)).isEqualTo(1);
    }

    @Test
    @DisplayName("D. JD 내용이 부족하면(SUCCEEDED·INSUFFICIENT) JD를 실패로 저장하고 서류 분석을 요청하지 않는다")
    void doesNotRequestWithInsufficientJd() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        JsonNode jdRequest = jdRequest(posting, 1);
        replyJd(jdRequest, owner, posting, "INSUFFICIENT", 1);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                !attempts.findByEventId(jdRequest.path("event_id").asText()).orElseThrow().isRequested());

        PostingJdAnalysis jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId(posting), 1).orElseThrow();
        assertThat(jd.getStatus()).isEqualTo(PostingJdAnalysis.Status.FAILED);
        assertThat(jd.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(jd.getErrorCode()).isEqualTo("JD_CONTENT_INSUFFICIENT");
        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.JD)).isEmpty();
        assertThat(analysisCount(posting)).isZero();
        expectRequests(posting, DOCUMENT_REQUESTED, 0);
    }

    @Test
    @DisplayName("E. 서류 분석이 실패한 뒤 서류를 고쳐 분석하기를 누르면 새 제출 버전으로 서류만 요청하고 이전 제출본과 PDF는 그대로 둔다")
    void requestsNewSubmissionVersion() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        completeJd(owner, posting, 1, "OK");
        failDocument(owner, posting, documentRequest(posting, 1, 1));
        String firstKey = keyOf("a.pdf");

        saveFinalEssay(owner.auth(), posting, "수정 답변");
        assertThat(writePortfolio(owner.auth(), HttpMethod.PATCH, posting, null, "b.pdf").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        JsonNode data = accepted(analyze(owner.auth(), posting));

        assertThat(data.path("requestedStage").asText()).isEqualTo("DOCUMENT");
        assertThat(submissionsOf(posting)).extracting(PostingDocumentSubmission::getSubmissionVersion).containsExactly(1, 2);
        JsonNode request = documentRequest(posting, 1, 2);
        assertThat(request.at("/data/essay/0/answer").asText()).isEqualTo("수정 답변");
        assertThat(request.at("/data/portfolio/file/key").asText()).isEqualTo(keyOf("b.pdf"));
        expectRequests(posting, DOCUMENT_REQUESTED, 2);
        expectRequests(posting, JD_REQUESTED, 1);
        List<PostingDocumentSubmission> all = submissionsOf(posting);
        assertThat(all.get(0).getSnapshot().get("essay")).isEqualTo(List.of(Map.of("question", "지원 동기", "answer", "최종 답변")));
        assertThat(all.get(0).getPortfolioFileKey()).isEqualTo(firstKey);
        assertThat(files).containsKey(firstKey);
    }

    @Test
    @DisplayName("F. JD 실패 뒤 공고를 고치면 이전 JD 결과로 요청하지 않고, 늦은 이전 회신을 무시한 뒤 새 JD 성공 때 확정한 제출본으로 서류를 요청한다")
    void requestsAgainForNewJdVersion() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");
        accepted(analyze(owner.auth(), posting));
        JsonNode firstJd = jdRequest(posting, 1);
        jdService.complete(firstJd.path("event_id").asText(), new PostingJdAnalysisCompletedData(applicantId(owner),
                posting, 1, PostingJdAnalysisCompletedData.Outcome.FAILED,
                new PostingJdAnalysisCompletedData.Failure("JD_ANALYSIS", "INTERNAL"),
                null, null, null, null, List.of(), List.of(), List.of(), List.of()));

        ResponseEntity<JsonNode> patched = http.exchange(POSTINGS + "/" + posting, HttpMethod.PATCH,
                new HttpEntity<>("{\"description\":\"변경 본문\"}", json(owner.auth())), JsonNode.class);
        assertThat(patched.getBody().at("/data/jdVersion").asInt()).isEqualTo(2);
        expectRequests(posting, JD_REQUESTED, 1);
        assertThat(accepted(analyze(owner.auth(), posting)).path("requestedStage").asText()).isEqualTo("JD");
        JsonNode secondJd = jdRequest(posting, 2);
        assertThat(secondJd.at("/data/description").asText()).isEqualTo("변경 본문");
        assertThat(jdAnalyses.findCurrent(postingId(posting), 1)).isEmpty();
        // 이전 버전의 늦은 회신(jd_version 있음·없음)은 같은 리스너가 먼저 처리하고 무시한다.
        replyJd(firstJd, owner, posting, "OK", 1);
        replyJd(firstJd, owner, posting, "OK", null);
        replyJd(secondJd, owner, posting, "OK", 2);

        JsonNode request = documentRequest(posting, 2, 1);
        assertSameDocuments(request, onlySubmission(posting));
        assertThat(attemptService.acceptedEventId(postingId(posting), Stage.JD))
                .contains(secondJd.path("event_id").asText());
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(analysisCount(posting)).isEqualTo(1);
        assertError(submit(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
    }

    @Test
    @DisplayName("G. 같은 서류를 반복 제출해도 제출 버전은 하나이고 요청하지 않으며, 분석하기는 그 제출본을 재사용하고 진행 중 재요청은 거절한다")
    void doesNotRepeatSameDocuments() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");

        for (int attempt = 0; attempt < 3; attempt++) {
            JsonNode data = accepted(submit(owner.auth(), posting));
            assertThat(data.path("submissionVersion").asInt()).isEqualTo(1);
            assertThat(data.path("changed").asBoolean()).isEqualTo(attempt == 0);
            assertThat(data.path("analysisStatus").asText()).isEqualTo("NOT_REQUESTED");
        }
        expectRequests(posting, JD_REQUESTED, 0);

        accepted(analyze(owner.auth(), posting));
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");
        completeJd(owner, posting, 1, "OK");
        documentRequest(posting, 1, 1);
        assertError(analyze(owner.auth(), posting), HttpStatus.CONFLICT, "POSTING_ANALYSIS_IN_PROGRESS");

        expectRequests(posting, JD_REQUESTED, 1);
        expectRequests(posting, DOCUMENT_REQUESTED, 1);
        assertThat(submissionsOf(posting)).hasSize(1);
        assertThat(analysisCount(posting)).isEqualTo(1);
    }

    @Test
    @DisplayName("H. 분석하기나 JD 성공 처리의 트랜잭션이 롤백되면 제출본·요청 행도 요청 이벤트도 남지 않는다")
    void publishesNothingOnRollback() {
        Owner owner = owner();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        String requested = completePosting(owner, "a.pdf");

        transactions.executeWithoutResult(status -> {
            assertThat(analysisRequests.request(owner.publicId(), requested).requestedStage()).isEqualTo(Stage.JD);
            status.setRollbackOnly();
        });

        assertThat(submissionsOf(requested)).isEmpty();
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId(requested), 1)).isEmpty();
        expectRequests(requested, JD_REQUESTED, 0);

        String waiting = completePosting(owner, "b.pdf");
        accepted(analyze(owner.auth(), waiting));
        JsonNode jdRequest = jdRequest(waiting, 1);
        transactions.executeWithoutResult(status -> {
            jdService.complete(jdRequest.path("event_id").asText(), new PostingJdAnalysisCompletedData(
                    applicantId(owner), waiting, null, PostingJdAnalysisCompletedData.Outcome.SUCCEEDED, null,
                    PostingJdAnalysis.JdStatus.OK, "개발", "백엔드", null, List.of(), List.of(), List.of(), List.of()));
            assertThat(analysisCount(waiting)).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(analysisCount(waiting)).isZero();
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId(waiting), 1).orElseThrow().getStatus())
                .isEqualTo(PostingJdAnalysis.Status.REQUESTED);
        expectRequests(waiting, DOCUMENT_REQUESTED, 0);
    }

    // ===================== AI 큐 =====================

    private static final EventType JD_REQUESTED = EventType.POSTING_JD_ANALYSIS_REQUESTED;
    private static final EventType DOCUMENT_REQUESTED = EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED;

    /** AI 큐에서 받은 요청을 공고별로 모은다. 테스트마다 공고가 달라 다른 테스트의 요청과 섞이지 않는다. */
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
        assertThat(found).hasSize(1);
        JsonNode request = found.get(0);
        assertThat(request.path("version").asText()).isEqualTo("1.0");
        assertThat(analyses.findByEventId(request.path("event_id").asText())).get()
                .extracting(PostingDocumentAnalysis::getJdVersion, PostingDocumentAnalysis::getSubmissionVersion)
                .containsExactly(jdVersion, submissionVersion);
        return request;
    }

    private List<JsonNode> documentRequestsOf(String posting, int jdVersion, int submissionVersion) {
        return requestsOf(posting, DOCUMENT_REQUESTED).stream()
                .filter(body -> body.at("/data/jd_version").asInt() == jdVersion
                        && body.at("/data/submission_version").asInt() == submissionVersion)
                .toList();
    }

    /** order번째 JD 요청에 AI 대신 성공 회신을 보내고 현재 버전 성공이 저장될 때까지 기다린다. */
    private JsonNode completeJd(Owner owner, String posting, int order, String jdStatus) {
        JsonNode request = jdRequest(posting, order);
        replyJd(request, owner, posting, jdStatus, null);
        await().atMost(Duration.ofSeconds(10)).until(() -> jdAnalyses.findCurrent(postingId(posting),
                jdbc.queryForObject("select jd_version from applicant_job_postings where public_id = ?",
                        Integer.class, posting)).isPresent());
        return request;
    }

    private void replyJd(JsonNode request, Owner owner, String posting, String jdStatus, Integer jdVersion) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", applicantId(owner));
        data.put("posting_public_id", posting);
        data.put("outcome", "SUCCEEDED");
        data.put("jd_status", jdStatus);
        if ("OK".equals(jdStatus)) {
            data.put("job", "개발");
            data.put("role", "백엔드");
        }
        if (jdVersion != null) {
            data.put("jd_version", jdVersion);
        }
        var envelope = EventEnvelope.result(EventType.POSTING_JD_ANALYSIS_COMPLETED, data,
                UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_JD_ANALYSIS_COMPLETED), envelope);
    }

    /** AI 대신 서류 분석 실패 회신을 보내고 요청 행이 FAILED가 될 때까지 기다린다. */
    private void failDocument(Owner owner, String posting, JsonNode request) {
        Map<String, Object> data = new HashMap<>();
        data.put("applicant_id", applicantId(owner));
        data.put("posting_public_id", posting);
        data.put("jd_version", request.at("/data/jd_version").asInt());
        data.put("submission_version", request.at("/data/submission_version").asInt());
        data.put("outcome", "FAILED");
        data.put("error", Map.of("stage", "DOCUMENT", "code", "INTERNAL"));
        data.put("portfolio_status", "pdf");
        var envelope = EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, data,
                UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED), envelope);
        await().atMost(Duration.ofSeconds(10)).until(() -> "FAILED".equals(jdbc.queryForObject(
                "select status from posting_document_analyses where job_posting_id = ? and jd_version = ? "
                        + "and submission_version = ?", String.class, postingId(posting),
                request.at("/data/jd_version").asInt(), request.at("/data/submission_version").asInt())));
    }

    /** 요청 data의 서류 필드가 제출본 스냅샷과 같다. */
    private void assertSameDocuments(JsonNode request, PostingDocumentSubmission submission) {
        JsonNode documents = request.path("data").deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) documents)
                .remove(List.of("applicant_id", "posting_public_id", "jd_version", "submission_version"));
        assertThat(documents).isEqualTo(objectMapper.valueToTree(submission.getSnapshot()));
    }

    private JsonNode readTree(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Long postingId(String posting) {
        return jdbc.queryForObject("select job_posting_id from applicant_job_postings where public_id = ?",
                Long.class, posting);
    }

    private Long applicantId(Owner owner) {
        return applicants.findByPublicId(owner.publicId()).orElseThrow().getApplicantId();
    }

    private List<String> foreignKeyColumns(String constraint) {
        return jdbc.queryForList("""
                select a.attname from pg_constraint c
                join pg_attribute a on a.attrelid = c.conrelid and a.attnum = any(c.conkey)
                where c.conname = ?
                """, String.class, constraint);
    }

    private int analysisCount(String posting) {
        return jdbc.queryForObject("select count(*) from posting_document_analyses where job_posting_id = ?",
                Integer.class, postingId(posting));
    }

    // ===================== 준비 =====================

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
        createResume(owner.auth(), posting);
        assertThat(addCertificate(owner.auth(), posting, "정보처리기사").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(post(owner.auth(), POSTINGS + "/" + posting + "/resume/experiences", """
                {"companyName":"예시페이","position":"백엔드 개발자","employmentType":"FULL_TIME","employmentStatus":"EMPLOYED",
                 "startDate":"2023-01","duties":"결제 API 개발"}
                """).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        saveFinalEssay(owner.auth(), posting, "최종 답변");
        assertThat(writePortfolio(owner.auth(), HttpMethod.POST, posting, "포트폴리오", pdfName).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        return posting;
    }

    private String createPosting(HttpHeaders auth, String company) {
        ResponseEntity<JsonNode> response = post(auth, POSTINGS,
                "{\"companyName\":\"" + company + "\",\"positionName\":\"백엔드\",\"description\":\"공고 내용\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private void createResume(HttpHeaders auth, String posting) {
        assertThat(post(auth, POSTINGS + "/" + posting + "/resume", "{\"source\":\"EMPTY\"}").getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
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

    private String keyOf(String fileName) {
        return files.entrySet().stream().filter(entry -> entry.getValue().equals(fileName))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }

    private List<PostingDocumentSubmission> submissionsOf(String posting) {
        Long postingId = jdbc.queryForObject(
                "select job_posting_id from applicant_job_postings where public_id = ?", Long.class, posting);
        return submissions.findAll().stream()
                .filter(submission -> jdbc.queryForObject(
                        "select job_posting_id from posting_document_submissions where submission_id = ?",
                        Long.class, submission.getSubmissionId()).equals(postingId))
                .sorted((x, y) -> Integer.compare(x.getSubmissionVersion(), y.getSubmissionVersion()))
                .toList();
    }

    private PostingDocumentSubmission onlySubmission(String posting) {
        List<PostingDocumentSubmission> all = submissionsOf(posting);
        assertThat(all).isNotEmpty();
        return all.get(all.size() - 1);
    }

    // ===================== HTTP =====================

    private HttpHeaders auth(String publicId) {
        return auth(publicId, UserRole.APPLICANT);
    }

    private HttpHeaders auth(String publicId, UserRole role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, role, 0));
        ResponseEntity<JsonNode> response = http.exchange(POSTINGS, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        HttpCookie csrf = response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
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

    private void assertIncomplete(ResponseEntity<JsonNode> response, String missing) {
        assertError(response, HttpStatus.CONFLICT, "POSTING_DOCUMENTS_INCOMPLETE");
        assertThat(response.getBody().path("message").asText()).endsWith("missing=" + missing);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
