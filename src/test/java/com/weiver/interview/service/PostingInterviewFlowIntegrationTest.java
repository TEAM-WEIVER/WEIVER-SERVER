package com.weiver.interview.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.event.ApplicantAnalysisEventService;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.analysis.type.SkillCompetency;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.repository.ApplicantAnalysisSubmissionRepository;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantAnalysisSnapshotService;
import com.weiver.applicant.service.ApplicantAnalysisSubmissionService;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeScope;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.type.ApplicantStatus;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.applicant.type.Status;
import com.weiver.auth.controller.ApplicantAuthController;
import com.weiver.auth.controller.AuthController;
import com.weiver.auth.repository.ApplicantEmailSendLimitRepository;
import com.weiver.auth.repository.ApplicantEmailVerificationRepository;
import com.weiver.auth.repository.ApplicantPasswordReauthTokenRepository;
import com.weiver.auth.repository.ApplicantSignupTokenRepository;
import com.weiver.auth.repository.LoginAttemptRepository;
import com.weiver.auth.service.ApplicantAuthService;
import com.weiver.auth.service.ApplicantVerificationCodeGenerator;
import com.weiver.auth.service.AuthServiceImpl;
import com.weiver.auth.service.EmailVerificationService;
import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.common.UserRole;
import com.weiver.global.config.CorsConfig;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.config.RedisConfig;
import com.weiver.global.config.SecurityConfig;
import com.weiver.global.config.WebSocketConfig;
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
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.exception.handler.GlobalExceptionHandler;
import com.weiver.global.metrics.AiRoundtripMetrics;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.cookie.RefreshTokenCookieResolver;
import com.weiver.global.security.csrf.CsrfCookieFilter;
import com.weiver.global.security.handler.SecurityErrorResponseWriter;
import com.weiver.global.security.jwt.BearerTokenResolver;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.jwt.repository.BlacklistTokenRepository;
import com.weiver.global.security.jwt.repository.RefreshTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import com.weiver.global.security.websocket.WebSocketAuthChannelInterceptor;
import com.weiver.global.speech.config.SpeechProperties;
import com.weiver.global.speech.config.SpeechTtsExecutor;
import com.weiver.global.speech.service.SpeechSynthesizer;
import com.weiver.interview.controller.InterviewController;
import com.weiver.interview.controller.PostingInterviewController;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.request.InterviewStartRequest;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.event.dto.InterviewQuestionGeneratedData;
import com.weiver.interview.event.dto.InterviewReportCompletedData;
import com.weiver.interview.event.dto.InterviewTranscriptSavedData;
import com.weiver.interview.event.handler.InterviewQuestionGeneratedHandler;
import com.weiver.interview.event.handler.InterviewReportCompletedHandler;
import com.weiver.interview.event.handler.InterviewTranscriptSavedHandler;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.interview.websocket.InterviewWebSocketController;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.PostingDocumentAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentSnapshotService;
import com.weiver.jobposting.service.PostingAnalysisPublishHelper;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.controller.PostingJdAnalysisController;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.lang.reflect.Type;
import java.net.HttpCookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

/**
 * 임시 PostgreSQL·Redis·RabbitMQ와 실제 HTTP·STOMP로 검증한다.
 * AI 회신 생성, S3와 TTS는 테스트 대역이다.
 */
@SpringBootTest(classes = PostingInterviewFlowIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
                "spring.config.location=optional:classpath:/posting-interview-wire-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "spring.rabbitmq.publisher-confirm-type=correlated",
                "weiver.applicant-analysis.deadline=PT1H",
                "weiver.rabbitmq.domain-exchange=domain.events",
                "weiver.rabbitmq.dead-letter-exchange=domain.events.dlx",
                "weiver.rabbitmq.spring-queue=spring.domain.events.queue",
                "weiver.rabbitmq.spring-dlq=spring.domain.events.dlq",
                "weiver.rabbitmq.ai-queue=ai.domain.events.queue",
                "weiver.rabbitmq.ai-dlq=ai.domain.events.dlq",
                "jwt.secret=posting-interview-wire-test-signing-key-012345",
                "jwt.access-token-expiration=60000",
                "jwt.refresh-token-expiration=600000",
                "cookie.refresh-token.name=refreshToken",
                "cookie.refresh-token.path=/",
                "cookie.refresh-token.same-site=Lax",
                "cookie.refresh-token.max-age=600",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class PostingInterviewFlowIntegrationTest {

    private static final Map<String, Double> CULTUREFIT = Map.of(
            "자기방향", 0.72, "자극", 0.55, "쾌락", 0.31, "성취", 0.84, "권력", 0.22,
            "안전", 0.61, "순응", 0.48, "전통", 0.35, "호의", 0.76, "보편주의", 0.69);

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties({RabbitMqProperties.class, SpeechProperties.class})
    @Import({PostingAnalysisPublishHelper.class, JpaAuditingConfig.class, QueryDslConfig.class, RedisConfig.class,
            SecurityConfig.class, CorsConfig.class, WebSocketConfig.class, WebSocketAuthChannelInterceptor.class,
            JwtAuthenticationFilter.class, JwtTokenProvider.class, BearerTokenResolver.class,
            BlacklistTokenRepository.class, RefreshTokenRepository.class, TokenVersionRepository.class,
            SecurityErrorResponseWriter.class, CsrfCookieFilter.class, CookieProvider.class, RefreshTokenCookieResolver.class,
            ApplicantAuthController.class, AuthController.class, ApplicantAuthService.class, AuthServiceImpl.class,
            LoginAttemptRepository.class, ApplicantVerificationCodeGenerator.class, GlobalExceptionHandler.class,
            InterviewWebSocketController.class, InterviewController.class, PostingInterviewController.class,
            InterviewFlowService.class, InterviewHistoryService.class, InterviewReportService.class,
            InterviewQuestionVoiceService.class, SpeechTtsExecutor.class,
            PostingJdAnalysisController.class, PostingJdAnalysisService.class, PostingJdAnalysisCompletedHandler.class,
            PostingDocumentAnalysisRequestService.class, PostingDocumentSnapshotService.class,
            PostingDocumentSubmissionService.class, PostingAnalysisRequestService.class,
            ResumeService.class, ResumeItemService.class, ApplicantProvider.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class,
            ApplicantJobPostingEssayService.class, ApplicationPortfolioService.class, ApplicantAnalysisSubmissionService.class,
            ApplicantAnalysisSnapshotService.class, CulturefitAxisService.class, AiRoundtripMetrics.class,
            RabbitTopologyConfig.class, RabbitMessageConfig.class, DomainEventPublisher.class, DomainEventListener.class,
            DomainEventDispatcher.class, EventEnvelopeValidator.class, InterviewQuestionGeneratedHandler.class,
            InterviewTranscriptSavedHandler.class, InterviewReportCompletedHandler.class})
    static class TestConfig {

        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return new PostgreSQLContainer<>("postgres:15-alpine");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
        }

        @Bean
        @ServiceConnection
        RabbitMQContainer rabbit() {
            return new RabbitMQContainer("rabbitmq:4.2.6-management");
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @MockitoBean private S3Service s3Service;
    @MockitoBean private SpeechSynthesizer speechSynthesizer;
    @MockitoBean private InterviewAnswerVoiceService interviewAnswerVoiceService;
    @MockitoBean private InterviewSessionService interviewSessionService;
    @MockitoBean private ApplicantAnalysisEventService applicantAnalysisEventService;
    @MockitoBean private ApplicantEmailSendLimitRepository emailSendLimitRepository;
    @MockitoBean private ApplicantEmailVerificationRepository emailVerificationRepository;
    @MockitoBean private ApplicantPasswordReauthTokenRepository passwordReauthTokenRepository;
    @MockitoBean private ApplicantSignupTokenRepository signupTokenRepository;
    @MockitoBean private EmailVerificationService emailVerificationService;

    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private RefreshTokenRepository refreshTokens;
    @Autowired private SimpMessagingTemplate stompMessages;
    @Autowired private SimpUserRegistry userRegistry;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RabbitTemplate rabbit;
    @Autowired private RabbitMqProperties rabbitProperties;
    @Autowired private InterviewFlowService flow;
    @Autowired private InterviewHistoryService history;
    @Autowired private ApplicantJobPostingService postings;
    @Autowired private ResumeService resumes;
    @Autowired private ResumeItemService resumeItems;
    @Autowired private ApplicantJobPostingEssayService essays;
    @Autowired private ApplicationPortfolioService portfolios;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantAnalysisSubmissionRepository submissionRepository;
    @Autowired private TechnicalSkillReportRepository technicalSkillReportRepository;
    @Autowired private InterviewSessionRepository sessionRepository;
    @Autowired private PostingJdAnalysisRepository jdAnalyses;
    @Autowired private PostingAnalysisRequestService analysisRequests;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("V5: 같은 구직자의 공고 A(2회)·B(1회) 면접이 공고별로 저장·조회되고, 질문부터 리포트까지 각 세션이 자기 리포트만 돌려준다")
    void postingInterviewFlow_IsolatedPerPostingAndSession() throws Exception {
        given(s3Service.privateUpload(any(), eq("portfolios"), anyString())).willReturn("portfolios/a.pdf");
        given(s3Service.resolveObjectLocation(anyString())).willAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));

        // given: 구직자와 공고 A·B, 공고 없는 기존 세션
        Applicant owner = applicantRepository.save(Applicant.builder().email("posting-owner@weiver.com").name("홍길동")
                .password(passwordEncoder.encode("local-test-password")).status(ApplicantStatus.ACTIVE).build());
        Applicant other = applicantRepository.save(Applicant.builder().email("posting-other@weiver.com").build());
        String ownerId = owner.getPublicId();
        String postingA = postings.create(ownerId, postingRequest("회사 A")).postingPublicId();
        String postingB = postings.create(ownerId, postingRequest("회사 B")).postingPublicId();
        String postingWithoutResume = postings.create(ownerId, postingRequest("회사 C")).postingPublicId();
        // #265: 공고 등록은 JD 분석을 요청하지 않는다.
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 500)).isNull();
        InterviewSession legacy = sessionRepository.save(InterviewSession.builder()
                .applicant(owner).quarter("2026Q2").sessionStatus(InterviewSessionStatus.REPORT_COMPLETED).build());

        // 공고별 서류: A는 마스터 복사 후 수정, B는 EMPTY 후 다른 항목
        resumeItems.addEducation(ResumeScope.master(ownerId), education("마스터 대학교"));
        ResumeResponseDTO resumeA = resumes.createApplicationResume(ownerId, postingA, new ResumeCreateRequestDTO(ResumeSource.MASTER));
        resumeItems.updateEducation(ResumeScope.application(ownerId, postingA),
                resumeA.educations().get(0).educationId(), education("A용 대학원"));
        resumes.createApplicationResume(ownerId, postingB, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        resumeItems.addCertificate(ResumeScope.application(ownerId, postingB),
                new CertificateItemRequestDTO("B용 자격증", LocalDate.of(2025, 1, 1), null, null));
        // 공고별 자기소개서 최종본(A·B 서로 다름), 포트폴리오는 A에만
        essays.saveFinal(ownerId, postingA, essay("A 지원 동기"));
        essays.saveFinal(ownerId, postingB, essay("B 지원 동기"));
        portfolios.create(ownerId, postingA, "A 포트폴리오",
                new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.4 a".getBytes(StandardCharsets.US_ASCII)));

        Resume appResumeA = resumes.requireApplicationResume(ownerId, postingA);
        Resume appResumeB = resumes.requireApplicationResume(ownerId, postingB);
        assertThat(appResumeA.getResumeId()).isNotEqualTo(appResumeB.getResumeId());
        assertThat(resumes.getApplicationResume(ownerId, postingA).educations())
                .extracting(e -> e.schoolName()).containsExactly("A용 대학원");
        assertThat(resumes.getApplicationResume(ownerId, postingB).educations()).isEmpty();
        assertThat(resumes.getApplicationResume(ownerId, postingB).certificates())
                .extracting(c -> c.certificateName()).containsExactly("B용 자격증");
        assertThat(essays.findFinalItems(ownerId, postingA).orElseThrow().get(0).answer()).isEqualTo("A 지원 동기");
        assertThat(essays.findFinalItems(ownerId, postingB).orElseThrow().get(0).answer()).isEqualTo("B 지원 동기");
        assertThat(portfolios.findFile(ownerId, postingA)).isPresent();
        assertThat(portfolios.findFile(ownerId, postingB)).isEmpty();

        // 지원자 분석 COMPLETED와 기술 리포트 완료 상태 준비(현재 시작 조건, 지원자 단위)
        prepareCompletedApplicantAnalysis(owner);

        HttpHeaders applicantHeaders = loginAndRefresh(owner.getEmail());
        verifyJdAnalysis(owner, other, postingA, postingB, postingWithoutResume, applicantHeaders);
        var frames = new LinkedBlockingQueue<JsonNode>();
        var subscribed = new AtomicBoolean();
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        var converter = new MappingJackson2MessageConverter();
        converter.setObjectMapper(objectMapper);
        client.setMessageConverter(converter);
        client.start();
        var connectHeaders = new StompHeaders();
        connectHeaders.set(HttpHeaders.AUTHORIZATION, applicantHeaders.getFirst(HttpHeaders.AUTHORIZATION));

        try {
            StompSession websocket = client.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), connectHeaders,
                    new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            websocket.subscribe("/user/queue/interviews", new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return JsonNode.class;
                }

                @Override
                public void handleFrame(StompHeaders headers, Object payload) {
                    JsonNode frame = (JsonNode) payload;
                    if (frame.path("type").asText().equals("SUBSCRIPTION_CHECK")) {
                        subscribed.set(true);
                    } else {
                        frames.add(frame);
                    }
                }
            });
            await().atMost(Duration.ofSeconds(5)).until(() -> {
                stompMessages.convertAndSendToUser(ownerId, "/queue/interviews", Map.of("type", "SUBSCRIPTION_CHECK"));
                return subscribed.get();
            });

            // A에서 두 번, B에서 한 번 시작한다.
            UUID a1 = start(websocket, frames, postingA);
            UUID a2 = start(websocket, frames, postingA);
            UUID b1 = start(websocket, frames, postingB);

            // then: 세션 job_posting_id와 공고별 목록
            assertThat(jobPostingIdOf(a1)).isEqualTo(postingIdOf(postingA));
            assertThat(jobPostingIdOf(a2)).isEqualTo(postingIdOf(postingA));
            assertThat(jobPostingIdOf(b1)).isEqualTo(postingIdOf(postingB));
            assertThat(jobPostingIdOf(legacy.getInterviewSessionId())).isNull();
            assertThat(history.listByPosting(ownerId, postingA)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                    .containsExactlyInAnyOrder(a1, a2)
                    .doesNotContain(legacy.getInterviewSessionId());
            assertThat(history.listByPosting(ownerId, postingB)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                    .containsExactly(b1);
            assertThat(history.listByPosting(ownerId, postingWithoutResume)).isEmpty();
            InterviewSessionDetailResponseDTO legacyDetail = history.getDetail(ownerId, legacy.getInterviewSessionId());
            assertThat(legacyDetail.postingPublicId()).isNull();
            assertThat(legacyDetail.report()).isNull();

            // 이력서 없는 공고·타인 접근
            assertBusiness(() -> flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingWithoutResume)),
                    ErrorCode.RESUME_NOT_FOUND);
            assertBusiness(() -> flow.startInterview(other.getPublicId(), new InterviewStartRequest("TECHNICAL", postingA)),
                    ErrorCode.JOB_POSTING_NOT_FOUND);
            assertBusiness(() -> history.listByPosting(other.getPublicId(), postingA), ErrorCode.JOB_POSTING_NOT_FOUND);
            assertBusiness(() -> history.getDetail(other.getPublicId(), a1), ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
            assertThat(sessionRepository.count()).isEqualTo(4);

            var firstRequests = new java.util.HashMap<UUID, JsonNode>();
            for (UUID sessionId : List.of(a1, a2, b1)) {
                JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
                assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(sessionId.equals(b1) ? postingB : postingA);
                assertThat(request.at("/data/job").asText()).isEqualTo("DEVELOPER");
                assertThat(request.at("/data/role").asText()).isEqualTo("BACKEND");
                firstRequests.put(sessionId, request);
            }

            // 격리 브로커에서 실제 요청을 소비한 테스트 AI가 동일 세션의 회신을 발행한다.
            Long applicantId = owner.getApplicantId();
            for (UUID sessionId : List.of(a1, a2, b1)) {
                reply(firstRequests.get(sessionId), EventType.INTERVIEW_QUESTION_GENERATED,
                        new InterviewQuestionGeneratedData(applicantId, sessionId, "S_01_00", 1, "첫 질문"));
                assertThat(frame(frames, "QUESTION_READY").path("interview_session_id").asText()).isEqualTo(sessionId.toString());

                websocket.send("/app/interviews/" + sessionId + "/answers",
                        Map.of("question_code", "S_01_00", "sequence", 1, "answer", "답변 " + sessionId));
                assertThat(frame(frames, "ANSWER_ACCEPTED").path("interview_session_id").asText()).isEqualTo(sessionId.toString());
                var next = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
                assertThat(next.at("/data/posting_public_id")).isEqualTo(firstRequests.get(sessionId).at("/data/posting_public_id"));
                reply(next, EventType.INTERVIEW_QUESTION_GENERATED,
                        new InterviewQuestionGeneratedData(applicantId, sessionId, "E_01_00", 2, "종료"));
                assertThat(frame(frames, "INTERVIEW_FINISHED").path("interview_session_id").asText()).isEqualTo(sessionId.toString());
            }

            // 세션마다 다른 기준 점수(AI 평가 형식 criteria_summary.logic.score)로 리포트를 구분한다
            Map<UUID, Integer> scores = Map.of(a1, 3, a2, 4, b1, 5);
            for (UUID sessionId : List.of(a1, a2, b1)) {
                var analysis = http.exchange("/api/interviews/" + sessionId + "/analysis", HttpMethod.POST,
                        new HttpEntity<>(applicantHeaders), JsonNode.class);
                assertThat(analysis.getStatusCode().is2xxSuccessful()).isTrue();
                JsonNode transcriptRequest = nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId);
                assertThat(transcriptRequest.at("/data/skill_interview/turns"))
                        .extracting(turn -> turn.path("answer").asText())
                        .containsExactly("답변 " + sessionId);
                reply(transcriptRequest, EventType.INTERVIEW_TRANSCRIPT_SAVED,
                        new InterviewTranscriptSavedData(applicantId, sessionId, true));
                var next = nextRequest(EventType.INTERVIEW_REPORT_REQUESTED, sessionId);
                assertThat(next.at("/data/posting_public_id")).isEqualTo(firstRequests.get(sessionId).at("/data/posting_public_id"));
                reply(next, EventType.INTERVIEW_REPORT_COMPLETED,
                        new InterviewReportCompletedData(applicantId, sessionId, "홍길동",
                                List.of("Spring"), List.of(),
                                evaluation(scores.get(sessionId)),
                                CULTUREFIT, null));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(history.getDetail(ownerId, sessionId).status()).isEqualTo("REPORT_COMPLETED"));
                assertThat(get(applicantHeaders, "/api/interviews/" + sessionId)
                        .at("/report/skill_analysis/criteria_summary/logic/score").asInt()).isEqualTo(scores.get(sessionId));
            }
            // 제출 뒤에도 같은 공고(A)·다른 공고(B)에서 새 면접을 바로 시작할 수 있고, 세션은 그 공고에 연결된다(#241)
            UUID a3 = start(websocket, frames, postingA);
            UUID b2 = start(websocket, frames, postingB);
            assertThat(jobPostingIdOf(a3)).isEqualTo(postingIdOf(postingA));
            assertThat(jobPostingIdOf(b2)).isEqualTo(postingIdOf(postingB));
            assertThat(get(applicantHeaders, "/api/job-postings/" + postingA + "/interviews")).hasSize(3);
            assertThat(get(applicantHeaders, "/api/job-postings/" + postingB + "/interviews")).hasSize(2);

            // then: 각 상세가 자기 세션의 리포트만 돌려준다
            for (UUID sessionId : List.of(a1, a2, b1)) {
                InterviewSessionDetailResponseDTO detail = history.getDetail(ownerId, sessionId);
                assertThat(detail.status()).isEqualTo("REPORT_COMPLETED");
                assertThat(detail.report()).isNotNull();
                Map<?, ?> criteriaSummary = (Map<?, ?>) detail.report().skillAnalysis().get("criteria_summary");
                assertThat(((Number) ((Map<?, ?>) criteriaSummary.get("logic")).get("score")).intValue())
                        .isEqualTo(scores.get(sessionId));
                assertThat(detail.report().cultureAnalysis()).containsKey("culture_axis");
            }
            assertThat(history.getDetail(ownerId, a1).postingPublicId()).isEqualTo(postingA);
            assertThat(history.getDetail(ownerId, b1).postingPublicId()).isEqualTo(postingB);
            assertThat(history.getDetail(ownerId, legacy.getInterviewSessionId()).report()).isNull();
            assertThat(history.listByPosting(ownerId, postingA))
                    .extracting(InterviewSessionSummaryResponseDTO::interviewSessionId, InterviewSessionSummaryResponseDTO::status)
                    .containsExactlyInAnyOrder(
                            tuple(a1, "REPORT_COMPLETED"),
                            tuple(a2, "REPORT_COMPLETED"),
                            tuple(a3, "WAITING_FOR_QUESTION"));
            assertThat(history.listByPosting(ownerId, postingB)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                    .containsExactlyInAnyOrder(b1, b2);
            websocket.disconnect();
        } finally {
            client.stop();
        }
    }

    @Test
    @DisplayName("이미 발급된 기업 토큰의 HTTP·재발급·STOMP 접근을 차단한다")
    void rejectsPreviouslyIssuedCompanyCredentials() {
        String companyId = UUID.randomUUID().toString();
        String access = tokens.createAccessToken(companyId, UserRole.COMPANY, 0);
        String refresh = tokens.createRefreshToken(companyId, UserRole.COMPANY, 0);
        refreshTokens.save(companyId, UserRole.COMPANY, refresh, tokens.getRefreshTokenExpirationMillis());

        var headers = new HttpHeaders();
        headers.setBearerAuth(access);
        assertForbidden(http.exchange("/api/job-postings", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class));

        var csrf = cookie(http.getForEntity("/api/auth/csrf", JsonNode.class).getHeaders(), "XSRF-TOKEN");
        var reissueHeaders = new HttpHeaders();
        reissueHeaders.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue() + "; refreshToken=" + refresh);
        reissueHeaders.add("X-XSRF-TOKEN", csrf.getValue());
        assertForbidden(http.exchange("/api/auth/reissue", HttpMethod.POST, new HttpEntity<>(reissueHeaders), JsonNode.class));
        assertThat(refreshTokens.matches(companyId, UserRole.COMPANY, refresh)).isTrue();

        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.start();
        try {
            var connectHeaders = new StompHeaders();
            connectHeaders.set(HttpHeaders.AUTHORIZATION, "Bearer " + access);
            var connection = client.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                    connectHeaders, new StompSessionHandlerAdapter() {});
            assertThatThrownBy(() -> connection.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(java.util.concurrent.ExecutionException.class);
            assertThat(userRegistry.getUser(companyId)).isNull();
        } finally {
            client.stop();
        }
    }

    /** AI 평가(EvidenceReport) 발췌: status complete, 7개 기준(#251). 논리성 점수로 세션을 구분하고 나머지는 근거 부족이다. */
    private Map<String, Object> evaluation(int logicScore) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        for (String key : SkillCompetency.ASSESSMENT_CRITERIA_KEYS) {
            Map<String, Object> unscored = new HashMap<>();
            unscored.put("score", null);
            criteria.put(key, unscored);
        }
        criteria.put("logic", Map.of("score", logicScore));
        return Map.of("status", "complete", "criteria_summary", criteria);
    }

    private void assertForbidden(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("FORBIDDEN");
    }

    private HttpHeaders loginAndRefresh(String email) {
        var login = http.postForEntity("/api/auth/applicants/login",
                Map.of("email", email, "password", "local-test-password"), JsonNode.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        var csrfResponse = http.getForEntity("/api/auth/csrf", JsonNode.class);
        HttpCookie csrf = cookie(csrfResponse.getHeaders(), "XSRF-TOKEN");
        HttpCookie refresh = cookie(login.getHeaders(), "refreshToken");
        var headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue() + "; " + refresh.getName() + "=" + refresh.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        var refreshed = http.exchange("/api/auth/reissue", HttpMethod.POST, new HttpEntity<>(headers), JsonNode.class);
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = refreshed.getBody().at("/data/accessToken").asText();
        assertThat(accessToken).isNotBlank();
        headers.setBearerAuth(accessToken);
        headers.set(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        return headers;
    }

    private HttpCookie cookie(HttpHeaders headers, String name) {
        return headers.getOrEmpty(HttpHeaders.SET_COOKIE).stream().flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals(name)).findFirst().orElseThrow();
    }

    private JsonNode get(HttpHeaders headers, String path) {
        var response = http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().path("data");
    }

    private UUID start(StompSession websocket, LinkedBlockingQueue<JsonNode> frames, String postingPublicId)
            throws InterruptedException {
        websocket.send("/app/interviews/start", Map.of("interview_type", "TECHNICAL", "posting_public_id", postingPublicId));
        return UUID.fromString(frame(frames, "SESSION_STARTED").path("interview_session_id").asText());
    }

    private JsonNode frame(LinkedBlockingQueue<JsonNode> frames, String type) throws InterruptedException {
        JsonNode frame = frames.poll(10, TimeUnit.SECONDS);
        assertThat(frame).as(type).isNotNull();
        assertThat(frame.path("type").asText()).isEqualTo(type);
        return frame;
    }

    private JsonNode nextJd(String posting) throws Exception {
        var message = rabbit.receive(rabbitProperties.aiQueue(), 10_000);
        assertThat(message).isNotNull();
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("posting.jd.analysis.requested");
        JsonNode request = objectMapper.readTree(message.getBody());
        assertThat(request.path("event_type").asText()).isEqualTo("POSTING_JD_ANALYSIS_REQUESTED");
        assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(posting);
        return request;
    }

    /** #265: JD 분석은 '분석하기'로만 요청하고, 진행 중·JD 성공 뒤에는 공고 수정을 거절한다. */
    private void verifyJdAnalysis(Applicant owner, Applicant other, String a, String b, String c,
                                  HttpHeaders headers) throws Exception {
        String path = "/api/job-postings/" + a + "/jd-analysis";
        String user = owner.getPublicId();
        Long id = owner.getApplicantId();
        Long pk = postingIdOf(a);
        assertThat(get(headers, path).path("status").asText()).isEqualTo("NOT_REQUESTED");
        assertThat(jdAnalyses.findCurrent(pk, 1)).isEmpty();
        var foreign = new HttpHeaders();
        foreign.setBearerAuth(tokens.createAccessToken(other.getPublicId(), UserRole.APPLICANT, 0));
        for (String target : List.of(a, UUID.randomUUID().toString())) {
            var response = http.exchange("/api/job-postings/" + target + "/jd-analysis", HttpMethod.GET,
                    new HttpEntity<>(foreign), JsonNode.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("JOB_POSTING_NOT_FOUND");
        }

        var change = new ApplicantJobPostingUpdateRequestDTO(null, null, "변경 본문", null, false);
        postings.updateNote(user, a, new ApplicantJobPostingNoteRequestDTO("노트"));
        postings.update(user, a, new ApplicantJobPostingUpdateRequestDTO(null, null, null, "https://example.org", true));
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            postings.update(user, a, change);
            assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(pk, 2)).isEmpty();
            tx.setRollbackOnly();
        });
        postings.update(user, a, change);
        postings.update(user, a, change);
        // 등록·수정은 요청하지 않는다.
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(pk, 2)).isEmpty();

        // 이력서가 없는 공고는 분석하기를 거절하고 아무것도 발행하지 않는다.
        assertBusiness(() -> analysisRequests.request(user, c), ErrorCode.POSTING_DOCUMENTS_INCOMPLETE);
        analysisRequests.request(user, a);
        var current = nextJd(a);
        assertThat(current.at("/data/description").asText()).isEqualTo("변경 본문");
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(pk, 2).orElseThrow().getEventId())
                .isEqualTo(current.path("event_id").asText());
        analysisRequests.request(user, b);
        var failed = nextJd(b);
        // 분석 중에는 공고를 고칠 수 없다.
        assertBusiness(() -> postings.update(user, a, new ApplicantJobPostingUpdateRequestDTO("새 회사", null, null, null, false)),
                ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);

        reply(current, EventType.POSTING_JD_ANALYSIS_COMPLETED,
                Map.of("applicant_id", id, "posting_public_id", a, "outcome", "SUCCEEDED", "jd_status", "OK",
                        "job", "기획", "role", "제품", "tech_stack", List.of(),
                        "culture_signals", List.of(Map.of("text", "협업", "source_url", "https://example.org"))));
        reply(failed, EventType.POSTING_JD_ANALYSIS_COMPLETED,
                Map.of("applicant_id", id, "posting_public_id", b, "outcome", "FAILED",
                        "error", Map.of("stage", "JD", "code", "INVALID")));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(jdAnalyses.findCurrent(pk, 2)).isPresent();
            assertThat(get(headers, "/api/job-postings/" + b + "/jd-analysis").path("status").asText()).isEqualTo("FAILED");
        });
        var result = get(headers, path);
        assertThat(result.path("jdVersion").asInt()).isEqualTo(2);
        assertThat(result.path("jdStatus").asText()).isEqualTo("OK");
        assertThat(result.at("/result/cultureSignals/0/sourceUrl").asText()).isEqualTo("https://example.org");
        assertThat(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingIdOf(b), 1)
                .orElseThrow().getErrorCode()).isEqualTo("INVALID");
        // A의 JD 성공은 분석하기에서 확정한 제출본으로 서류 분석을 잇는다.
        var document = objectMapper.readTree(rabbit.receive(rabbitProperties.aiQueue(), 10_000).getBody());
        assertThat(document.path("event_type").asText()).isEqualTo("POSTING_DOCUMENT_ANALYSIS_REQUESTED");
        assertThat(document.at("/data/posting_public_id").asText()).isEqualTo(a);
        assertThat(document.at("/data/jd_version").asInt()).isEqualTo(2);
        assertThat(document.at("/data/submission_version").asInt()).isEqualTo(1);

        // JD가 성공한 공고는 서류 분석이 진행 중이어도 고칠 수 없고(JD 잠금 우선), 실패한 공고는 고친 뒤 새 JD 버전으로 다시 요청한다.
        assertBusiness(() -> postings.update(user, a, change), ErrorCode.POSTING_JD_LOCKED);
        postings.update(user, b, new ApplicantJobPostingUpdateRequestDTO("새 회사", null, null, null, false));
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
        analysisRequests.request(user, b);
        var company = nextJd(b);
        assertThat(company.at("/data/company_name").asText()).isEqualTo("새 회사");
        assertThat(company.path("event_id")).isNotEqualTo(failed.path("event_id"));
        assertThat(get(headers, "/api/job-postings/" + b + "/jd-analysis").path("jdVersion").asInt()).isEqualTo(2);
        assertThat(get(headers, "/api/job-postings/" + b + "/jd-analysis").path("status").asText())
                .isEqualTo("REQUESTED");

        var constraints = jdbcTemplate.queryForList("""
                select pg_get_constraintdef(oid) from pg_constraint
                where conrelid = 'posting_jd_analyses'::regclass
                """, String.class);
        assertThat(constraints).contains("PRIMARY KEY (jd_analysis_id)", "UNIQUE (event_id)",
                "UNIQUE (job_posting_id, jd_version)",
                "FOREIGN KEY (job_posting_id) REFERENCES applicant_job_postings(job_posting_id)");
    }

    private JsonNode nextRequest(EventType type, UUID sessionId) throws Exception {
        var message = rabbit.receive(rabbitProperties.aiQueue(), 10_000);
        assertThat(message).as(type.name()).isNotNull();
        JsonNode body = objectMapper.readTree(message.getBody());
        assertThat(body.path("event_type").asText()).isEqualTo(type.name());
        assertThat(body.at("/data/interview_session_id").asText()).isEqualTo(sessionId.toString());
        return body;
    }

    private void reply(JsonNode request, EventType type, Object data) {
        var envelope = EventEnvelope.result(type, data, UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(), EventRoutingKeys.from(type), envelope);
    }

    private void prepareCompletedApplicantAnalysis(Applicant owner) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Applicant managed = applicantRepository.findById(owner.getApplicantId()).orElseThrow();
            OffsetDateTime now = OffsetDateTime.now();
            ApplicantAnalysisSubmission submission = ApplicantAnalysisSubmission.request(
                    managed, 1, UUID.randomUUID().toString(), Map.of(), "hash", now, Duration.ofHours(1));
            submission.markCompleted(null, null, now);
            submissionRepository.save(submission);
            // 운영의 제출 트랜잭션과 같은 경로로 현재 제출 버전을 DB에 쓴다(필드는 updatable=false).
            applicantRepository.updateCurrentSubmissionVersion(managed.getApplicantId(), 1);
            managed.pointToSubmission(1);
            technicalSkillReportRepository.save(TechnicalSkillReport.builder()
                    .applicant(managed).job("DEVELOPER").role("BACKEND").skillTags(List.of("Java")).build());
        });
    }

    private Long jobPostingIdOf(UUID sessionId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM interview_sessions WHERE interview_session_id = ?", Long.class, sessionId);
    }

    private Long postingIdOf(String postingPublicId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM applicant_job_postings WHERE public_id = ?", Long.class, postingPublicId);
    }

    private void assertBusiness(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOf(BusinessException.class).extracting("code").isEqualTo(code);
    }

    private ApplicantJobPostingRequestDTO postingRequest(String companyName) {
        return new ApplicantJobPostingRequestDTO(companyName, "백엔드", companyName + " 공고 내용", null);
    }

    private EducationItemRequestDTO education(String schoolName) {
        return new EducationItemRequestDTO(Degree.BACHELOR, schoolName, "컴퓨터공학", null, null,
                YearMonth.of(2019, 3), YearMonth.of(2023, 2), Status.GRADUATED);
    }

    private ApplicantJobPostingEssayRequestDTO essay(String answer) {
        return new ApplicantJobPostingEssayRequestDTO(List.of(new ApplicantJobPostingEssayRequestDTO.Item("지원 동기", answer)));
    }
}
