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
import com.weiver.applicant.repository.ResumeRepository;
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
import com.weiver.interview.dto.response.InterviewTurnDTO;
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
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.handler.PostingDocumentAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.InterviewReadinessService;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 임시 PostgreSQL·Redis·RabbitMQ와 실제 HTTP·STOMP로 검증한다.
 * AI 회신 생성, S3와 TTS는 테스트 대역이다.
 *
 * <p>공고별 분석은 '분석하기' 요청 부분만 대역이다. 요청이 남겼을 행(제출본, JD·서류 분석, 시도)을 리포지토리로 직접 저장하고,
 * 서류 분석 회신은 실제 RabbitMQ로 보내 운영 핸들러가 반영하게 한다. 그래서 공고 등록이 분석을 자동 요청하는지에 기대지 않는다.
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
            PostingDocumentAnalysisResultService.class, PostingDocumentAnalysisCompletedHandler.class,
            InterviewReadinessService.class,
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
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private PostingDocumentSubmissionRepository documentSubmissions;
    @Autowired private PostingDocumentAnalysisRepository documentAnalyses;
    @Autowired private PostingAnalysisAttemptRepository attempts;
    @Autowired private PostingDocumentAnalysisResultService documentResults;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    /** 같은 브로커를 쓰는 앞선 테스트의 요청이 남지 않게 한다. */
    @BeforeEach
    void purgeAiQueue() {
        rabbit.execute(channel -> channel.queuePurge(rabbitProperties.aiQueue()));
    }

    @Test
    @DisplayName("V5: 같은 구직자의 공고 A(2회)·B(1회) 면접이 공고별로 저장·조회되고, 질문부터 리포트까지 각 세션이 자기 리포트만 돌려준다")
    void postingInterviewFlow_IsolatedPerPostingAndSession() throws Exception {
        given(s3Service.privateUpload(any(), eq("portfolios"), anyString())).willReturn("portfolios/a.pdf");
        given(s3Service.resolveObjectLocation(anyString())).willAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));

        long sessionsBefore = sessionRepository.count();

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

        HttpHeaders applicantHeaders = loginAndRefresh(owner.getEmail());
        verifyJdAnalysis(owner, other, postingA, postingB, postingWithoutResume, applicantHeaders);
        // 공고별 서류 분석 최초 성공(현재 시작 조건). 공고마다 직무가 다르다.
        succeedAnalysis(postingA, "DEVELOPER", "BACKEND");
        succeedAnalysis(postingB, "DEVELOPER", "FRONTEND");
        Wire wire = connect(ownerId, applicantHeaders.getFirst(HttpHeaders.AUTHORIZATION));
        StompSession websocket = wire.session();
        LinkedBlockingQueue<JsonNode> frames = wire.frames();

        try {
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
            assertThat(sessionRepository.count()).isEqualTo(sessionsBefore + 4);

            var firstRequests = new java.util.HashMap<UUID, JsonNode>();
            for (UUID sessionId : List.of(a1, a2, b1)) {
                JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
                assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(sessionId.equals(b1) ? postingB : postingA);
                assertThat(request.at("/data/job").asText()).isEqualTo("DEVELOPER");
                assertThat(request.at("/data/role").asText()).isEqualTo(sessionId.equals(b1) ? "FRONTEND" : "BACKEND");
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
                assertThat(next.at("/data/job")).isEqualTo(firstRequests.get(sessionId).at("/data/job"));
                assertThat(next.at("/data/role")).isEqualTo(firstRequests.get(sessionId).at("/data/role"));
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
            wire.close();
        }
    }

    @Test
    @DisplayName("#261: 공통 분석 이력이 없는 구직자도 JD INSUFFICIENT 뒤 서류에서 직무가 확정되면 포트폴리오 없이 시작한다")
    void start_NewApplicantWithoutPortfolio_AfterInsufficientJd() throws Exception {
        // given: JD 요청까지만 대역이고, JD 회신부터는 실제 이벤트로 잇는다.
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        PostingJdAnalysis jd = requestJd(posting, null);
        replyJd(applicant, posting, jd.getEventId(), Map.of("outcome", "SUCCEEDED", "jd_status", "INSUFFICIENT"));
        JsonNode documentRequest = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED);
        assertThat(documentRequest.at("/data/posting_public_id").asText()).isEqualTo(posting);
        replyDocument(posting, documentRequest.path("event_id").asText(), "DEVELOPER", "BACKEND", "none", null);
        assertThat(count("applicant_analysis_submissions", applicant)).isZero();
        assertThat(count("technical_skill_reports", applicant)).isZero();

        // when
        try (Wire wire = connect(applicant)) {
            Rows before = rows();
            UUID sessionId = start(wire.session(), wire.frames(), posting);

            // then: 면접 질문 요청 하나만 나가고 분석 행은 늘지 않는다.
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId), posting, "BACKEND");
            assertAiQueueEmpty();
            assertThat(rows()).isEqualTo(before.withSessions(1));
        }
    }

    /** 시작할 수 없는 공고 상태. 메시지는 STOMP ERROR 프레임에 그대로 나가야 한다. */
    enum BlockedState {
        NOT_STARTED("공고 분석을 시작하지 않았습니다. 분석을 완료한 뒤 면접을 진행해 주세요."),
        JD_IN_PROGRESS("공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요."),
        JD_FAILED("공고 내용 분석에 실패했습니다. 분석을 다시 요청해 주세요."),
        DOCUMENT_IN_PROGRESS("공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요."),
        DOCUMENT_FAILED("지원 서류 분석에 실패했습니다. 분석을 다시 요청해 주세요."),
        PORTFOLIO_FAILED("포트폴리오를 분석하지 못했습니다. 포트폴리오 파일을 확인한 뒤 분석을 다시 요청해 주세요."),
        JOB_MISSING("지원 직군과 직무를 확인하지 못했습니다. 지원 서류를 보완한 뒤 분석을 다시 요청해 주세요."),
        ROLE_MISSING("지원 직군과 직무를 확인하지 못했습니다. 지원 서류를 보완한 뒤 분석을 다시 요청해 주세요.");

        private final String message;

        BlockedState(String message) {
            this.message = message;
        }
    }

    @ParameterizedTest
    @EnumSource(BlockedState.class)
    @DisplayName("#261: 공고 분석이 끝나지 않은 상태면 공통 분석이 완료돼 있어도 사유를 알리고 부수 효과 없이 거절한다")
    void start_RejectsWhenPostingAnalysisIsNotReady(BlockedState state) throws Exception {
        // given: 공통 분석은 성공해 있다. 옛 기준이라면 시작되는 상황이다.
        Applicant applicant = newApplicant();
        prepareCompletedApplicantAnalysis(applicant);
        String posting = newPosting(applicant);
        prepare(applicant, posting, state);

        // when & then
        try (Wire wire = connect(applicant)) {
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", state.message);
        }
    }

    @Test
    @DisplayName("#261: 타인 공고, 없는 공고, 이력서 없는 공고는 부수 효과 없이 거절한다")
    void start_RejectsForeignMissingAndResumelessPosting() throws Exception {
        // given
        Applicant applicant = newApplicant();
        Applicant other = newApplicant();
        String foreign = newPosting(other);
        succeedAnalysis(foreign, "DEVELOPER", "BACKEND");
        String withoutResume = savePosting(applicant);

        // when & then
        try (Wire wire = connect(applicant)) {
            for (String posting : List.of(foreign, UUID.randomUUID().toString())) {
                assertStartRejected(wire, posting, "JOB_POSTING_NOT_FOUND", ErrorCode.JOB_POSTING_NOT_FOUND.defaultMessage);
            }
            assertStartRejected(wire, withoutResume, "RESUME_NOT_FOUND", ErrorCode.RESUME_NOT_FOUND.defaultMessage);
        }
    }

    @Test
    @DisplayName("#261: 서류 분석이 실패하면 거절하고, 재시도가 성공하면 그 결과로 시작한다")
    void start_AllowsAfterDocumentRetrySucceeds() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        failDocument(posting, requestDocument(posting, null));

        try (Wire wire = connect(applicant)) {
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.DOCUMENT_FAILED.message);

            // when: 재시도 요청은 대역, 회신은 실제 이벤트다.
            String retryId = UUID.randomUUID().toString();
            inTransaction(() -> attempts.save(PostingAnalysisAttempt.retry(
                    currentDocument(posting), retryId, OffsetDateTime.now())));
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED",
                    BlockedState.DOCUMENT_IN_PROGRESS.message);
            replyDocument(posting, retryId, "DEVELOPER", "FRONTEND", "none", null);

            // then
            UUID sessionId = start(wire.session(), wire.frames(), posting);
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId), posting, "FRONTEND");
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#261: 분석 성공 1회로 같은 공고에서 두 번 면접하면 세션·리포트가 독립이고 첫 리포트와 분석 이력은 그대로다")
    void repeatedInterviews_ReuseAnalysisAndKeepReportsIndependent() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String ownerId = applicant.getPublicId();
        String posting = newPosting(applicant);
        succeedAnalysis(posting, "DEVELOPER", "BACKEND");

        try (Wire wire = connect(applicant)) {
            Rows before = rows();

            // when: 1회차
            UUID first = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, first, posting, "BACKEND", 2);
            InterviewSessionDetailResponseDTO firstDetail = history.getDetail(ownerId, first);
            Map<String, Object> firstReport = reportRow(first);

            // when: 2회차
            UUID second = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, second, posting, "BACKEND", 5);

            // then
            assertThat(second).isNotEqualTo(first);
            assertThat(reportRow(second).get("report_id")).isNotEqualTo(firstReport.get("report_id"));
            assertThat(logicScore(second, ownerId)).isEqualTo(5);
            assertThat(logicScore(first, ownerId)).isEqualTo(2);
            assertThat(reportRow(first)).isEqualTo(firstReport);
            assertThat(history.getDetail(ownerId, first)).usingRecursiveComparison().isEqualTo(firstDetail);
            assertThat(rows()).isEqualTo(before.withSessions(2));
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#261: 공통 분석이 없는 구직자의 면접 스킬 태그가 리포트 상세에 나온다")
    void report_KeepsSkillTagsForApplicantWithoutCommonAnalysis() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(posting, "DEVELOPER", "BACKEND");
        assertThat(count("technical_skill_reports", applicant)).isZero();

        // when
        UUID sessionId;
        try (Wire wire = connect(applicant)) {
            sessionId = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, sessionId, posting, "BACKEND", 3);
        }

        // then
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0));
        assertThat(get(headers, "/api/interviews/" + sessionId + "/report").at("/skill_fit/skill_tags"))
                .extracting(JsonNode::asText).containsExactly("Spring");
        assertThat(jdbcTemplate.queryForMap("select job, role from technical_skill_reports where applicant_id = ?",
                applicant.getApplicantId())).containsEntry("job", null).containsEntry("role", null);
    }

    @Test
    @DisplayName("#261: 서류 성공 반영이 공고를 잠그고 있으면 면접 시작은 커밋을 기다렸다가 그 성공 결과로 시작한다")
    void start_WaitsForPostingLockAndUsesCommittedSuccess() throws Exception {
        // given: 서류 분석 진행 중. 잠그지 않고 읽으면 '진행 중'으로 거절될 상태다.
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        String eventId = requestDocument(posting, null);

        try (Wire wire = connect(applicant)) {
            inTransaction(() -> {
                // 회신 처리와 같은 서비스가 공고를 잠그고 성공을 반영한다. 아직 커밋하지 않는다.
                documentResults.complete(eventId, new PostingDocumentAnalysisCompletedData(applicant.getApplicantId(),
                        posting, 1, 1, PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null,
                        PostingJdAnalysis.JdStatus.INSUFFICIENT, "DEVELOPER", "FRONTEND", "none", null));
                Integer lockHolder = jdbcTemplate.queryForObject("select pg_backend_pid()", Integer.class);

                // when
                wire.session().send("/app/interviews/start",
                        Map.of("interview_type", "TECHNICAL", "posting_public_id", posting));

                // then: 시작 요청이 이 트랜잭션의 공고 잠금을 기다린다.
                // Awaitility의 별도 스레드라 다른 연결로 조회한다(같은 트랜잭션에서는 pg_stat_activity가 갱신되지 않는다).
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject("""
                        select count(*) from pg_stat_activity
                        where wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))
                          and query like '%applicant_job_postings%'
                        """, Integer.class, lockHolder) == 1);
                assertThat(wire.frames()).isEmpty();
            });

            // then: 커밋된 성공 결과로 시작한다.
            UUID sessionId = started(wire.frames());
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId), posting, "FRONTEND");
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#261: 진행 중 마스터 이력서·공통 리포트·다른 공고 분석이 바뀌고 답변에 다른 공고 ID가 와도 세션 공고의 값을 끝까지 쓴다")
    void session_KeepsItsPostingAnalysisUntilReport() throws Exception {
        // given
        Applicant applicant = newApplicant();
        prepareCompletedApplicantAnalysis(applicant);
        String postingA = newPosting(applicant);
        String postingB = newPosting(applicant);
        succeedAnalysis(postingA, "DEVELOPER", "BACKEND");

        try (Wire wire = connect(applicant)) {
            UUID a = start(wire.session(), wire.frames(), postingA);
            JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, a);
            assertQuestionRequest(request, postingA, "BACKEND");

            // when: 진행 중에 다른 근거가 모두 바뀐다.
            resumeItems.addEducation(ResumeScope.master(applicant.getPublicId()), education("바뀐 대학교"));
            jdbcTemplate.update("update technical_skill_reports set job = 'DESIGNER', role = 'UX' where applicant_id = ?",
                    applicant.getApplicantId());
            succeedAnalysis(postingB, "DEVELOPER", "FRONTEND");

            // then: 후속 질문 2회와 리포트 요청
            for (int sequence = 1; sequence <= 2; sequence++) {
                request = answer(wire, applicant, a, request, sequence, Map.of("posting_public_id", postingB));
                assertQuestionRequest(request, postingA, "BACKEND");
                assertThat(request.at("/data/sequence").asInt()).isEqualTo(sequence + 1);
            }
            completeReport(wire, applicant, a, request, 3, postingA, 4);

            UUID b = start(wire.session(), wire.frames(), postingB);
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, b), postingB, "FRONTEND");
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#261: 공고 없는 과거 세션과 인정된 성공이 없는 세션의 후속 질문은 거절하고 답변도 저장하지 않으며 과거 기록은 조회된다")
    void answer_RejectsSessionWithoutUsableAnalysis() throws Exception {
        // given: 공통 분석은 성공해 있어도 근거로 쓰지 않는다.
        Applicant applicant = newApplicant();
        prepareCompletedApplicantAnalysis(applicant);
        String posting = newPosting(applicant);
        UUID withoutPosting = saveQuestionReadySession(applicant, null);
        UUID withoutSuccess = saveQuestionReadySession(applicant, posting);

        try (Wire wire = connect(applicant)) {
            Map<UUID, String> messages = new LinkedHashMap<>();
            messages.put(withoutPosting, "지원 공고가 연결되지 않은 면접은 이어서 진행할 수 없습니다. 공고를 선택해 새 면접을 시작해 주세요.");
            messages.put(withoutSuccess, BlockedState.NOT_STARTED.message);
            for (var entry : messages.entrySet()) {
                // when
                wire.session().send("/app/interviews/" + entry.getKey() + "/answers",
                        Map.of("question_code", "S_01_00", "sequence", 1, "answer", "답변"));

                // then
                JsonNode error = frame(wire.frames(), "ERROR");
                assertThat(error.path("error_code").asText()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
                assertThat(error.path("message").asText()).isEqualTo(entry.getValue());
                InterviewSession session = sessionRepository.findByInterviewSessionId(entry.getKey()).orElseThrow();
                assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
                assertThat(session.getTranscript().get(0).answer()).isNull();
            }
            assertAiQueueEmpty();
        }
        assertThat(history.getDetail(applicant.getPublicId(), withoutPosting).postingPublicId()).isNull();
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
        return started(frames);
    }

    /** 공통 분석 발행부는 목이라 AI 큐에 남지 않으므로 호출 여부로 확인한다. */
    private UUID started(LinkedBlockingQueue<JsonNode> frames) throws InterruptedException {
        UUID sessionId = UUID.fromString(frame(frames, "SESSION_STARTED").path("interview_session_id").asText());
        verifyNoInteractions(applicantAnalysisEventService);
        return sessionId;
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
        JsonNode body = nextMessage(type);
        assertThat(body.at("/data/interview_session_id").asText()).isEqualTo(sessionId.toString());
        return body;
    }

    private void reply(JsonNode request, EventType type, Object data) {
        var envelope = EventEnvelope.result(type, data, UUID.randomUUID().toString(), request.path("event_id").asText());
        rabbit.convertAndSend(rabbitProperties.domainExchange(), EventRoutingKeys.from(type), envelope);
    }

    @Test
    @DisplayName("병합 시험: 실제 분석하기 1회로 두 번 면접하고 추가 분석은 0회다")
    void mergeCheck_RealAnalysisButtonThenTwoInterviews() throws Exception {
        Applicant applicant = newApplicant();
        String user = applicant.getPublicId();
        String posting = postings.create(user, postingRequest("실제 버튼")).postingPublicId();
        resumes.createApplicationResume(user, posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        essays.saveFinal(user, posting, essay("동기"));
        assertAiQueueEmpty();
        try (Wire wire = connect(applicant)) {
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.NOT_STARTED.message);
            analysisRequests.request(user, posting);
            JsonNode jd = nextJd(posting);
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.JD_IN_PROGRESS.message);
            replyJd(applicant, posting, jd.path("event_id").asText(),
                    Map.of("outcome", "SUCCEEDED", "jd_status", "INSUFFICIENT"));
            JsonNode document = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED);
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.DOCUMENT_IN_PROGRESS.message);
            failDocument(posting, document.path("event_id").asText());
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.DOCUMENT_FAILED.message);
            analysisRequests.request(user, posting);
            JsonNode retried = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED);
            replyDocument(posting, retried.path("event_id").asText(), "DEVELOPER", "BACKEND", "none", null);
            Rows before = rows();
            UUID first = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, first, posting, "BACKEND", 2);
            UUID second = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, second, posting, "BACKEND", 5);
            assertThat(logicScore(first, user)).isEqualTo(2);
            assertThat(logicScore(second, user)).isEqualTo(5);
            assertThat(rows()).isEqualTo(before.withSessions(2));
            assertAiQueueEmpty();
        }
    }

    // ===================== 공고별 분석 준비 =====================

    private Applicant newApplicant() {
        return applicantRepository.save(Applicant.builder()
                .email(UUID.randomUUID() + "@weiver.com").name("홍길동").status(ApplicantStatus.ACTIVE).build());
    }

    /** 공고 등록 서비스는 버전에 따라 JD 분석을 자동 요청하므로 리포지토리로 저장한다. */
    private String savePosting(Applicant applicant) {
        return postingRepository.save(ApplicantJobPosting.builder().applicant(applicant)
                .companyName("회사").positionName("직무").description("본문").build()).getPublicId();
    }

    /** 공고별 이력서까지 있는 공고. */
    private String newPosting(Applicant applicant) {
        String posting = savePosting(applicant);
        inTransaction(() -> resumeRepository.save(Resume.application(applicant, posting(posting))));
        return posting;
    }

    private ApplicantJobPosting posting(String postingPublicId) {
        return postingRepository.findById(postingIdOf(postingPublicId)).orElseThrow();
    }

    private void prepare(Applicant applicant, String posting, BlockedState state) throws Exception {
        switch (state) {
            case NOT_STARTED -> { }
            case JD_IN_PROGRESS -> requestJd(posting, null);
            case JD_FAILED -> {
                PostingJdAnalysis jd = requestJd(posting, null);
                replyJd(applicant, posting, jd.getEventId(), Map.of("outcome", "FAILED",
                        "error", Map.of("stage", "JD", "code", "INTERNAL")));
            }
            case DOCUMENT_IN_PROGRESS -> requestDocument(posting, null);
            case DOCUMENT_FAILED -> failDocument(posting, requestDocument(posting, null));
            case PORTFOLIO_FAILED -> replyDocument(posting, requestDocument(posting, "portfolios/a.pdf"),
                    "DEVELOPER", "BACKEND", "unavailable", "FILE_ERROR");
            case JOB_MISSING -> replyDocument(posting, requestDocument(posting, null), null, "BACKEND", "none", null);
            case ROLE_MISSING -> replyDocument(posting, requestDocument(posting, null), "DEVELOPER", " ", "none", null);
        }
    }

    /** '분석하기' 대역: 제출본, JD 요청 행, JD 시도를 저장한다. 실제 요청 이벤트는 발행하지 않는다. */
    private PostingJdAnalysis requestJd(String postingPublicId, String portfolioKey) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            ApplicantJobPosting posting = posting(postingPublicId);
            PostingDocumentSubmission submission = submission(posting, portfolioKey);
            PostingJdAnalysis jd = jdAnalyses.save(new PostingJdAnalysis(
                    posting, posting.getJdVersion(), UUID.randomUUID().toString(), OffsetDateTime.now()));
            attempts.save(PostingAnalysisAttempt.first(jd, submission));
            return jd;
        });
    }

    /**
     * 서류 분석 요청까지의 대역. 현재 JD 버전을 직접 성공시키고 서류 요청 행과 시도를 저장한다.
     * JD 회신을 실제 이벤트로 보내면 서버가 서류 분석을 스스로 요청하므로 여기서는 보내지 않는다.
     *
     * @return 회신의 correlation_id로 쓸 요청 event_id
     */
    private String requestDocument(String postingPublicId, String portfolioKey) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            ApplicantJobPosting posting = posting(postingPublicId);
            Long postingId = posting.getJobPostingId();
            PostingDocumentSubmission submission = submission(posting, portfolioKey);
            PostingJdAnalysis jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId, posting.getJdVersion())
                    .orElseGet(() -> requestJd(postingPublicId, portfolioKey));
            if (jd.getStatus() == PostingJdAnalysis.Status.REQUESTED) {
                boolean first = attempts.findByPostingIdAndStageAndAcceptedTrue(postingId, PostingAnalysisAttempt.Stage.JD)
                        .isEmpty();
                jd.succeed(PostingJdAnalysis.JdStatus.INSUFFICIENT, null);
                attempts.findByEventId(jd.getEventId()).orElseThrow().finishJd(first);
            }
            return documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                            postingId, jd.getJdVersion(), submission.getSubmissionVersion())
                    .orElseGet(() -> {
                        PostingDocumentAnalysis document = documentAnalyses.save(PostingDocumentAnalysis.request(
                                submission, jd, UUID.randomUUID().toString(), OffsetDateTime.now()));
                        attempts.save(PostingAnalysisAttempt.first(document));
                        return document;
                    }).getEventId();
        });
    }

    private PostingDocumentSubmission submission(ApplicantJobPosting posting, String portfolioKey) {
        return documentSubmissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(posting.getJobPostingId())
                .orElseGet(() -> documentSubmissions.save(PostingDocumentSubmission.submit(posting, 1,
                        Map.of("educations", List.of(), "experiences", List.of(), "certifications", List.of(),
                                "awards", List.of(), "essay", List.of()),
                        "hash", portfolioKey, OffsetDateTime.now())));
    }

    private void succeedAnalysis(String posting, String job, String role) {
        String eventId = requestDocument(posting, null);
        boolean attached = documentSubmissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(postingIdOf(posting))
                .orElseThrow().getPortfolioFileKey() != null;
        replyDocument(posting, eventId, job, role, attached ? "pdf" : "none", null);
    }

    private PostingDocumentAnalysis currentDocument(String posting) {
        return documentAnalyses.findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(postingIdOf(posting))
                .orElseThrow();
    }

    private void replyJd(Applicant applicant, String posting, String eventId, Map<String, Object> outcome) {
        Map<String, Object> data = new HashMap<>(outcome);
        data.put("applicant_id", applicant.getApplicantId());
        data.put("posting_public_id", posting);
        sendResult(EventType.POSTING_JD_ANALYSIS_COMPLETED, data, eventId);
        awaitFinished(eventId);
    }

    /** AI의 서류 분석 성공 회신. 인정할지는 서버가 판단한다. */
    private void replyDocument(String posting, String eventId, String job, String role,
                               String portfolioStatus, String portfolioIssue) {
        sendDocument(posting, eventId, PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED, null, job, role,
                portfolioStatus, portfolioIssue);
    }

    private void failDocument(String posting, String eventId) {
        sendDocument(posting, eventId, PostingDocumentAnalysisCompletedData.Outcome.FAILED,
                new PostingDocumentAnalysisCompletedData.Failure("DOCUMENT_ANALYSIS", "INTERNAL"), null, null, null, null);
    }

    private void sendDocument(String posting, String eventId, PostingDocumentAnalysisCompletedData.Outcome outcome,
                              PostingDocumentAnalysisCompletedData.Failure error, String job, String role,
                              String portfolioStatus, String portfolioIssue) {
        PostingAnalysisAttempt attempt = attempts.findByEventId(eventId).orElseThrow();
        Long applicantId = jdbcTemplate.queryForObject(
                "SELECT applicant_id FROM applicant_job_postings WHERE public_id = ?", Long.class, posting);
        sendResult(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, new PostingDocumentAnalysisCompletedData(
                applicantId, posting, attempt.getJdVersion(), attempt.getSubmissionVersion(), outcome, error,
                PostingJdAnalysis.JdStatus.INSUFFICIENT, job, role, portfolioStatus, portfolioIssue), eventId);
        awaitFinished(eventId);
    }

    private void sendResult(EventType type, Object data, String correlationId) {
        rabbit.convertAndSend(rabbitProperties.domainExchange(), EventRoutingKeys.from(type),
                EventEnvelope.result(type, data, UUID.randomUUID().toString(), correlationId));
    }

    /** 운영 핸들러가 회신을 반영해 시도가 끝날 때까지 기다린다. */
    private void awaitFinished(String eventId) {
        await().atMost(Duration.ofSeconds(10)).until(() ->
                attempts.findByEventId(eventId).orElseThrow().getStatus() != PostingAnalysisAttempt.Status.REQUESTED);
    }

    private void inTransaction(Runnable action) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> action.run());
    }

    private UUID saveQuestionReadySession(Applicant applicant, String postingPublicId) {
        return sessionRepository.save(InterviewSession.builder().applicant(applicant)
                .jobPosting(postingPublicId == null ? null : posting(postingPublicId))
                .quarter("2026Q2").sessionStatus(InterviewSessionStatus.QUESTION_READY)
                .transcript(List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문"))).build())
                .getInterviewSessionId();
    }

    // ===================== 면접 진행과 단언 =====================

    /** 인증한 STOMP 연결 하나와 그 연결이 받은 면접 메시지. */
    private record Wire(WebSocketStompClient client, StompSession session, LinkedBlockingQueue<JsonNode> frames)
            implements AutoCloseable {
        @Override
        public void close() {
            client.stop();
        }
    }

    private Wire connect(Applicant applicant) throws Exception {
        String token = tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0);
        return connect(applicant.getPublicId(), "Bearer " + token);
    }

    private Wire connect(String applicantPublicId, String authorization) throws Exception {
        var frames = new LinkedBlockingQueue<JsonNode>();
        var subscribed = new AtomicBoolean();
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        var converter = new MappingJackson2MessageConverter();
        converter.setObjectMapper(objectMapper);
        client.setMessageConverter(converter);
        client.start();
        var connectHeaders = new StompHeaders();
        connectHeaders.set(HttpHeaders.AUTHORIZATION, authorization);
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
                stompMessages.convertAndSendToUser(applicantPublicId, "/queue/interviews", Map.of("type", "SUBSCRIPTION_CHECK"));
                return subscribed.get();
            });
            return new Wire(client, websocket, frames);
        } catch (Exception | Error e) {
            client.stop();
            throw e;
        }
    }

    /** 면접·분석 관련 전체 행 수. 시작 거절과 반복 면접의 부수 효과를 확인한다. */
    private record Rows(long sessions, long jdAnalyses, long documentAnalyses, long attempts, long submissions,
                        long applicantSubmissions) {
        Rows withSessions(int added) {
            return new Rows(sessions + added, jdAnalyses, documentAnalyses, attempts, submissions, applicantSubmissions);
        }
    }

    private Rows rows() {
        return new Rows(sessionRepository.count(), jdAnalyses.count(), documentAnalyses.count(), attempts.count(),
                documentSubmissions.count(), submissionRepository.count());
    }

    private long count(String table, Applicant applicant) {
        return jdbcTemplate.queryForObject("select count(*) from " + table + " where applicant_id = ?", Long.class,
                applicant.getApplicantId());
    }

    /** 발행은 커밋 직후 확인(confirm)까지 끝난 뒤 응답 프레임이 나가므로 짧게만 기다린다. */
    private void assertAiQueueEmpty() {
        assertThat(rabbit.receive(rabbitProperties.aiQueue(), 300)).isNull();
    }

    private void assertStartRejected(Wire wire, String posting, String errorCode, String message) throws Exception {
        Rows before = rows();
        wire.session().send("/app/interviews/start", Map.of("interview_type", "TECHNICAL", "posting_public_id", posting));
        JsonNode error = frame(wire.frames(), "ERROR");
        assertThat(error.path("error_code").asText()).isEqualTo(errorCode);
        assertThat(error.path("message").asText()).isEqualTo(message);
        assertThat(error.path("interview_session_id").isNull()).isTrue();
        assertThat(rows()).isEqualTo(before);
        assertAiQueueEmpty();
        verifyNoInteractions(applicantAnalysisEventService);
    }

    private void assertQuestionRequest(JsonNode request, String posting, String role) {
        assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(posting);
        assertThat(request.at("/data/job").asText()).isEqualTo("DEVELOPER");
        assertThat(request.at("/data/role").asText()).isEqualTo(role);
    }

    private JsonNode nextMessage(EventType type) throws Exception {
        var message = rabbit.receive(rabbitProperties.aiQueue(), 10_000);
        assertThat(message).as(type.name()).isNotNull();
        JsonNode body = objectMapper.readTree(message.getBody());
        assertThat(body.path("event_type").asText()).isEqualTo(type.name());
        return body;
    }

    /** 질문을 회신하고 답변을 보낸 뒤 다음 질문 요청을 돌려준다. extra는 답변 프레임에 덧붙일 임의 필드다. */
    private JsonNode answer(Wire wire, Applicant applicant, UUID sessionId, JsonNode request, int sequence,
                            Map<String, Object> extra) throws Exception {
        String code = "S_0" + sequence + "_00";
        reply(request, EventType.INTERVIEW_QUESTION_GENERATED, new InterviewQuestionGeneratedData(
                applicant.getApplicantId(), sessionId, code, sequence, "질문 " + sequence));
        frame(wire.frames(), "QUESTION_READY");
        Map<String, Object> body = new HashMap<>(extra);
        body.putAll(Map.of("question_code", code, "sequence", sequence, "answer", "답변 " + sequence));
        wire.session().send("/app/interviews/" + sessionId + "/answers", body);
        frame(wire.frames(), "ANSWER_ACCEPTED");
        return nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
    }

    /** 시작 직후의 세션을 질문 1개로 끝내고 리포트까지 완료한다. */
    private void finishInterview(Wire wire, Applicant applicant, UUID sessionId, String posting, String role, int score)
            throws Exception {
        JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
        assertQuestionRequest(request, posting, role);
        request = answer(wire, applicant, sessionId, request, 1, Map.of());
        assertQuestionRequest(request, posting, role);
        completeReport(wire, applicant, sessionId, request, 2, posting, score);
    }

    /** 종료 질문부터 리포트 완료까지 진행한다. 제출은 HTTP와 같은 서비스 메서드로 한다. */
    private void completeReport(Wire wire, Applicant applicant, UUID sessionId, JsonNode request, int endSequence,
                                String posting, int score) throws Exception {
        Long applicantId = applicant.getApplicantId();
        reply(request, EventType.INTERVIEW_QUESTION_GENERATED,
                new InterviewQuestionGeneratedData(applicantId, sessionId, "E_01_00", endSequence, "종료"));
        frame(wire.frames(), "INTERVIEW_FINISHED");
        flow.requestAnalysis(sessionId, applicant.getPublicId());
        reply(nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId), EventType.INTERVIEW_TRANSCRIPT_SAVED,
                new InterviewTranscriptSavedData(applicantId, sessionId, true));
        JsonNode reportRequest = nextRequest(EventType.INTERVIEW_REPORT_REQUESTED, sessionId);
        assertThat(reportRequest.at("/data/posting_public_id").asText()).isEqualTo(posting);
        reply(reportRequest, EventType.INTERVIEW_REPORT_COMPLETED, new InterviewReportCompletedData(applicantId, sessionId,
                "홍길동", List.of("Spring"), List.of(), evaluation(score), CULTUREFIT, null));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(history.getDetail(applicant.getPublicId(), sessionId).status()).isEqualTo("REPORT_COMPLETED"));
    }

    private Map<String, Object> reportRow(UUID sessionId) {
        return jdbcTemplate.queryForMap("""
                select report_id, skill_analysis::text as skill, culture_analysis::text as culture, update_time
                from detail_analysis_reports where interview_session_id = ?
                """, sessionId);
    }

    private int logicScore(UUID sessionId, String ownerId) {
        Map<?, ?> criteria = (Map<?, ?>) history.getDetail(ownerId, sessionId).report().skillAnalysis().get("criteria_summary");
        return ((Number) ((Map<?, ?>) criteria.get("logic")).get("score")).intValue();
    }

    /** 옛 시작 조건이던 지원자 공통 분석 완료 상태. 이제 면접 시작에 영향이 없어야 한다. */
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
