package com.weiver.interview.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.event.ApplicantAnalysisEventService;
import com.weiver.analysis.repository.CultureReportRepository;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.analysis.type.CulturefitStyle;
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
import com.weiver.applicant.service.ApplicantDataDeletionService;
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
import com.weiver.global.speech.dto.Transcription;
import com.weiver.global.speech.service.SpeechSynthesizer;
import com.weiver.global.speech.service.SpeechTranscriber;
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
import com.weiver.interview.service.InterviewFlowService.RecoveryResult;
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
import org.junit.jupiter.params.provider.NullAndEmptySource;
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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.util.LinkedMultiValueMap;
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
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.weiver.interview.type.InterviewSessionStatus.REPORT_REQUESTED;
import static com.weiver.interview.type.InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED;
import static com.weiver.interview.type.InterviewSessionStatus.WAITING_FOR_QUESTION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 임시 PostgreSQL·Redis·RabbitMQ와 실제 HTTP·STOMP로 검증한다.
 * AI 회신 생성, S3와 TTS는 테스트 대역이다.
 *
 * <p>공고별 분석은 실제 '분석하기' 서비스로 요청하고, 회신은 실제 RabbitMQ로 보내 운영 핸들러가 반영하게 한다.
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
            InterviewQuestionVoiceService.class, SpeechTtsExecutor.class, InterviewAnswerVoiceService.class,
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
    @MockitoBean private SpeechTranscriber speechTranscriber;
    @MockitoBean private InterviewSessionService interviewSessionService;
    @MockitoBean private ApplicantAnalysisEventService applicantAnalysisEventService;
    @MockitoBean private ApplicantEmailSendLimitRepository emailSendLimitRepository;
    @MockitoBean private ApplicantEmailVerificationRepository emailVerificationRepository;
    @MockitoBean private ApplicantPasswordReauthTokenRepository passwordReauthTokenRepository;
    @MockitoBean private ApplicantSignupTokenRepository signupTokenRepository;
    @MockitoBean private EmailVerificationService emailVerificationService;
    @MockitoBean private ApplicantDataDeletionService applicantDataDeletionService;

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
    @Autowired private InterviewReportCompletedHandler reportHandler;
    @Autowired private InterviewHistoryService history;
    @Autowired private InterviewReportService reportService;
    @Autowired private ApplicantJobPostingService postings;
    @Autowired private ResumeService resumes;
    @Autowired private ResumeItemService resumeItems;
    @Autowired private ApplicantJobPostingEssayService essays;
    @Autowired private ApplicationPortfolioService portfolios;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantAnalysisSubmissionRepository submissionRepository;
    @Autowired private TechnicalSkillReportRepository technicalSkillReportRepository;
    @Autowired private CultureReportRepository cultureReportRepository;
    @Autowired private DetailAnalysisReportRepository detailReports;
    @Autowired private InterviewSessionRepository sessionRepository;
    @Autowired private PostingJdAnalysisRepository jdAnalyses;
    @Autowired private PostingAnalysisRequestService analysisRequests;
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private PostingDocumentSubmissionRepository documentSubmissions;
    @Autowired private PostingDocumentAnalysisRepository documentAnalyses;
    @Autowired private PostingAnalysisAttemptRepository attempts;
    @Autowired private PostingDocumentAnalysisResultService documentResults;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private MeterRegistry meterRegistry;

    /** 같은 브로커를 쓰는 앞선 테스트의 메시지가 남지 않게 한다. */
    @BeforeEach
    void purgeQueues() {
        rabbit.execute(channel -> channel.queuePurge(rabbitProperties.aiQueue()));
        rabbit.execute(channel -> channel.queuePurge(rabbitProperties.springDlq()));
    }

    @Test
    @DisplayName("V5: 같은 구직자의 공고 A(2회)·B(1회) 면접이 공고별로 저장·조회되고, 질문부터 리포트까지 각 세션이 자기 리포트만 돌려준다")
    void postingInterviewFlow_IsolatedPerPostingAndSession() throws Exception {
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
        attachPortfolio(ownerId, postingA);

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
        // 위에서 요청한 분석의 회신: 공고별 서류 분석 최초 성공(현재 시작 조건). 공고마다 직무가 다르다.
        replyDocument(postingA, currentDocument(postingA).getEventId(), "DEVELOPER", "BACKEND", "pdf", null);
        String jdRequestB = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingIdOf(postingB), 2)
                .orElseThrow().getEventId();
        replyDocument(postingB, documentRequestAfterJd(owner, postingB, jdRequestB), "DEVELOPER", "FRONTEND", "none", null);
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
    @DisplayName("#261: 공통 분석 이력이 없는 구직자도 JD 성공 뒤 서류에서 직무가 확정되면 포트폴리오 없이 시작한다")
    void start_NewApplicantWithoutPortfolio_AfterJdSuccess() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        replyJd(applicant, posting, requestJd(applicant, posting), JD_SUCCESS);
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

    private static final Map<String, Object> JD_SUCCESS =
            Map.of("outcome", "SUCCEEDED", "jd_status", "OK", "job", "개발", "role", "백엔드");

    /** 시작할 수 없는 공고 상태. 메시지는 STOMP ERROR 프레임에 그대로 나가야 한다. */
    enum BlockedState {
        NOT_STARTED("공고 분석을 시작하지 않았습니다. 분석을 완료한 뒤 면접을 진행해 주세요."),
        JD_IN_PROGRESS("공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요."),
        JD_FAILED("공고 내용 분석에 실패했습니다. 분석을 다시 요청해 주세요."),
        JD_INSUFFICIENT("공고 내용이 부족합니다. 자격요건과 주요업무를 보완한 뒤 분석을 다시 요청해 주세요."),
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
        succeedAnalysis(other, foreign, "DEVELOPER", "BACKEND");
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
        failDocument(posting, requestDocument(applicant, posting));

        try (Wire wire = connect(applicant)) {
            assertStartRejected(wire, posting, "APPLICANT_ANALYSIS_NOT_COMPLETED", BlockedState.DOCUMENT_FAILED.message);

            // when
            analysisRequests.request(applicant.getPublicId(), posting);
            String retryId = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED).path("event_id").asText();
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
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");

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
    @DisplayName("#281: 같은 공고로 다시 면접해 다른 태그를 받아도 첫 리포트의 태그는 그대로다")
    void report_KeepsFirstSkillTagsAfterSecondInterview() throws Exception {
        // given: 같은 공고의 평가 대기 세션 둘
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        UUID first = saveReportRequestedSession(applicant, posting);
        UUID second = saveReportRequestedSession(applicant, posting);
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0));

        reportHandler.handle(reportResult(applicant, first, 2, "Spring"));
        assertThat(skillTags(headers, first)).containsExactly("Spring");

        // when
        reportHandler.handle(reportResult(applicant, second, 5, "Kafka"));

        // then
        assertThat(skillTags(headers, second)).containsExactly("Kafka");
        assertThat(skillTags(headers, first)).containsExactly("Spring");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("#281: 재면접이나 재수신의 태그가 null이거나 비면 그 리포트만 빈 배열이 되고 지원자 단위 태그는 남는다")
    void report_ReturnsEmptySkillTagsWhenEvaluationHasNone(List<String> noTags) {
        // given: 태그가 있는 첫 면접
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        UUID first = saveReportRequestedSession(applicant, posting);
        UUID second = saveReportRequestedSession(applicant, posting);
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0));
        reportHandler.handle(reportResult(applicant, first, 2, "Spring"));

        // when & then: 태그 없는 재면접
        reportHandler.handle(reportResult(applicant, second, 5, noTags));
        assertThat(storedSkillTags(second)).isEqualTo("[]");
        assertThat(skillTags(headers, second)).isEmpty();
        assertThat(skillTags(headers, first)).containsExactly("Spring");

        // when & then: 첫 면접의 평가 완료를 태그 없이 다시 받으면 다른 결과 필드처럼 덮어쓴다
        reportHandler.handle(reportResult(applicant, first, 4, noTags));
        assertThat(logicScore(first, applicant.getPublicId())).isEqualTo(4);
        assertThat(storedSkillTags(first)).isEqualTo("[]");
        assertThat(skillTags(headers, first)).isEmpty();
        assertThat(technicalSkillReportRepository.findByApplicant_ApplicantId(applicant.getApplicantId()).orElseThrow()
                .getSkillTags()).containsExactly("Spring");
    }

    @Test
    @DisplayName("#281: 면접별 태그가 null인 기존 리포트는 지원자 태그로 채우지 않고 빈 배열로 응답한다")
    void report_ReturnsEmptySkillTagsForReportSavedBeforeColumn() {
        // given
        Applicant applicant = newApplicant();
        UUID legacy = saveReportRequestedSession(applicant, newPosting(applicant));
        reportHandler.handle(reportResult(applicant, legacy, 2, "Spring"));
        jdbcTemplate.update("update detail_analysis_reports set skill_tags = null where interview_session_id = ?", legacy);
        assertThat(technicalSkillReportRepository.findByApplicant_ApplicantId(applicant.getApplicantId()).orElseThrow()
                .getSkillTags()).containsExactly("Spring");
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0));

        // when
        JsonNode tags = get(headers, "/api/interviews/" + legacy + "/report").at("/skill_fit/skill_tags");

        // then
        assertThat(tags.isArray()).isTrue();
        assertThat(tags).isEmpty();
        assertThat(storedSkillTags(legacy)).isNull();
    }

    @Test
    @DisplayName("#261: 공통 분석이 없는 구직자의 면접 스킬 태그가 리포트 상세에 나온다")
    void report_KeepsSkillTagsForApplicantWithoutCommonAnalysis() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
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
        String eventId = requestDocument(applicant, posting);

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
    @DisplayName("#277: 실제 분석·면접이 AI 응답을 기다리면 삭제를 거부하고, 리포트까지 나온 공고는 삭제해도 리포트 화면 조회가 모두 된다")
    void deletePosting_RejectsWhileAwaitingAiAndKeepsReport() throws Exception {
        // given: 분석 진행 중에는 삭제할 수 없다
        Applicant applicant = newApplicant();
        String user = applicant.getPublicId();
        String posting = newPosting(applicant);
        String jdEventId = requestJd(applicant, posting);
        assertBusiness(() -> postings.delete(user, posting), ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        String documentEventId = documentRequestAfterJd(applicant, posting, jdEventId);
        assertBusiness(() -> postings.delete(user, posting), ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        replyDocument(posting, documentEventId, "DEVELOPER", "BACKEND", "none", null);

        try (Wire wire = connect(applicant)) {
            // 첫 질문을 기다리는 동안에도 삭제할 수 없다
            UUID sessionId = start(wire.session(), wire.frames(), posting);
            assertBusiness(() -> postings.delete(user, posting), ErrorCode.POSTING_INTERVIEW_IN_PROGRESS);
            finishInterview(wire, applicant, sessionId, posting, "BACKEND", 3);

            // when
            postings.delete(user, posting);

            // then: 리포트 화면이 쓰는 조회는 모두 된다
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(tokens.createAccessToken(user, UserRole.APPLICANT, 0));
            assertThat(reportService.listReports(user)).singleElement().satisfies(report -> {
                assertThat(report.postingPublicId()).isEqualTo(posting);
                assertThat(report.companyName()).isEqualTo("회사");
                assertThat(report.latestInterviewSessionId()).isEqualTo(sessionId);
            });
            assertThat(get(headers, "/api/interviews/" + sessionId + "/report").at("/skill_fit/overall_score").isNumber())
                    .isTrue();
            assertThat(get(headers, "/api/interviews/" + sessionId + "/transcript").toString()).contains("답변 1");
            assertThat(get(headers, "/api/job-postings/" + posting + "/interviews")).hasSize(1);
            assertThat(postings.detail(user, posting).companyName()).isEqualTo("회사");
            assertThat(resumes.getApplicationResume(user, posting).postingPublicId()).isEqualTo(posting);

            // 새 작업은 모두 없는 공고로 거절한다
            assertThat(postings.list(user)).isEmpty();
            assertStartRejected(wire, posting, "JOB_POSTING_NOT_FOUND", ErrorCode.JOB_POSTING_NOT_FOUND.defaultMessage);
            for (Runnable write : List.<Runnable>of(
                    () -> postings.delete(user, posting),
                    () -> resumeItems.addEducation(ResumeScope.application(user, posting), education("대학교")),
                    () -> resumes.createApplicationResume(user, posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY)),
                    () -> essays.saveFinal(user, posting, essay("변경")),
                    () -> attachPortfolio(user, posting),
                    () -> analysisRequests.request(user, posting))) {
                assertBusiness(write, ErrorCode.JOB_POSTING_NOT_FOUND);
            }
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#277: 답변 도중인 면접은 공고를 삭제해도 이어서 리포트까지 완료할 수 있다")
    void deletePosting_KeepsAnsweringSessionUsable() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String user = applicant.getPublicId();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");

        try (Wire wire = connect(applicant)) {
            UUID sessionId = start(wire.session(), wire.frames(), posting);
            JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId);
            reply(request, EventType.INTERVIEW_QUESTION_GENERATED, new InterviewQuestionGeneratedData(
                    applicant.getApplicantId(), sessionId, "S_01_00", 1, "질문 1"));
            frame(wire.frames(), "QUESTION_READY");

            // when: 답변을 기다리는 동안 삭제한다
            postings.delete(user, posting);

            // then
            wire.session().send("/app/interviews/" + sessionId + "/answers",
                    Map.of("question_code", "S_01_00", "sequence", 1, "answer", "답변 1"));
            frame(wire.frames(), "ANSWER_ACCEPTED");
            completeReport(wire, applicant, sessionId,
                    nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, sessionId), 2, posting, 4);
            assertThat(reportService.listReports(user)).hasSize(1);
        }
        assertDlqEmpty();
    }

    @Test
    @DisplayName("#277: 삭제가 공고를 잠그고 있으면 면접 시작은 커밋을 기다렸다가 JOB_POSTING_NOT_FOUND로 거절된다")
    void start_WaitsForDeletionAndIsRejected() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
        Rows before = rows();

        try (Wire wire = connect(applicant)) {
            inTransaction(() -> {
                postings.delete(applicant.getPublicId(), posting);
                Integer lockHolder = jdbcTemplate.queryForObject("select pg_backend_pid()", Integer.class);

                // when
                wire.session().send("/app/interviews/start",
                        Map.of("interview_type", "TECHNICAL", "posting_public_id", posting));
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject("""
                        select count(*) from pg_stat_activity
                        where wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))
                          and query like '%applicant_job_postings%'
                        """, Integer.class, lockHolder) == 1);
            });

            // then
            assertThat(frame(wire.frames(), "ERROR").path("error_code").asText()).isEqualTo("JOB_POSTING_NOT_FOUND");
            assertThat(rows()).isEqualTo(before);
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
        succeedAnalysis(applicant, postingA, "DEVELOPER", "BACKEND");

        try (Wire wire = connect(applicant)) {
            UUID a = start(wire.session(), wire.frames(), postingA);
            JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, a);
            assertQuestionRequest(request, postingA, "BACKEND");

            // when: 진행 중에 다른 근거가 모두 바뀐다.
            resumeItems.addEducation(ResumeScope.master(applicant.getPublicId()), education("바뀐 대학교"));
            jdbcTemplate.update("update technical_skill_reports set job = 'DESIGNER', role = 'UX' where applicant_id = ?",
                    applicant.getApplicantId());
            succeedAnalysis(applicant, postingB, "PLANNER", "SERVICE");

            // then: 후속 질문 2회와 리포트 요청
            for (int sequence = 1; sequence <= 2; sequence++) {
                request = answer(wire, applicant, a, request, sequence, Map.of("posting_public_id", postingB));
                assertQuestionRequest(request, postingA, "BACKEND");
                assertThat(request.at("/data/sequence").asInt()).isEqualTo(sequence + 1);
            }
            completeReport(wire, applicant, a, request, 3, postingA, 4);

            UUID b = start(wire.session(), wire.frames(), postingB);
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, b), postingB, "PLANNER", "SERVICE");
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
    @DisplayName("#280: 이미 보낸 텍스트 답변은 다음 질문을 기다리는 중에도, 다음 질문이 온 뒤에도 거절하고 기록을 바꾸지 않는다")
    void resubmittedAnswer_IsRejectedAndKeepsRecord() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
        InterviewTurnDTO answered = new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변");
        InterviewTurnDTO current = InterviewTurnDTO.questionOnly("S_02_00", 2, "둘째 질문");
        UUID waiting = saveSession(applicant, posting, InterviewSessionStatus.WAITING_FOR_QUESTION, answered);
        UUID ready = saveSession(applicant, posting, InterviewSessionStatus.QUESTION_READY, answered, current);
        Map<String, Object> resubmission = Map.of("question_code", "S_01_00", "sequence", 1, "answer", "수정 답변");

        try (Wire wire = connect(applicant)) {
            // when & then: 다음 질문을 기다리는 중
            wire.session().send("/app/interviews/" + waiting + "/answers", resubmission);
            assertThat(frame(wire.frames(), "ERROR").path("error_code").asText())
                    .isEqualTo("INTERVIEW_QUESTION_NOT_READY");
            InterviewSession waitingSession = sessionRepository.findByInterviewSessionId(waiting).orElseThrow();
            assertThat(waitingSession.getTranscript()).containsExactly(answered);
            assertThat(waitingSession.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);

            // when & then: 다음 질문이 온 뒤
            wire.session().send("/app/interviews/" + ready + "/answers", resubmission);
            assertThat(frame(wire.frames(), "ERROR").path("error_code").asText()).isEqualTo("BAD_REQUEST");
            InterviewSession readySession = sessionRepository.findByInterviewSessionId(ready).orElseThrow();
            assertThat(readySession.getTranscript()).containsExactly(answered, current);
            assertThat(readySession.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
            assertAiQueueEmpty();
        }
    }

    @Test
    @DisplayName("#261: 실제 분석하기 진행 중·실패에는 시작을 막고, 재시도가 성공하면 추가 분석 없이 두 번 면접한다")
    void analysisRequest_BlocksStartUntilRetrySucceedsThenAllowsTwoInterviews() throws Exception {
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
                    JD_SUCCESS);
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

    @Test
    @DisplayName("#261: 공고 등록부터 포트폴리오 등록, 분석하기, 면접, 리포트, 재면접까지 이어지고 편집 잠금과 첫 기록이 유지된다")
    void fullFlow_WithPortfolio_KeepsEditLockAndFirstRecordThroughSecondInterview() throws Exception {
        // given: 공통 분석 이력이 없는 구직자가 공고와 서류를 등록한다. 등록만으로는 분석을 요청하지 않는다.
        Applicant applicant = newApplicant();
        String user = applicant.getPublicId();
        String posting = newPosting(applicant);
        resumeItems.addEducation(ResumeScope.application(user, posting), education("지원 대학교"));
        attachPortfolio(user, posting);
        assertAiQueueEmpty();
        assertThat(count("applicant_analysis_submissions", applicant)).isZero();

        // when: 분석하기 → JD 성공 → 서류 성공
        replyJd(applicant, posting, requestJd(applicant, posting), Map.of("outcome", "SUCCEEDED", "jd_status", "OK",
                "job", "공고 직군", "role", "공고 직무"));
        JsonNode documentRequest = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED);
        assertThat(documentRequest.at("/data/posting_public_id").asText()).isEqualTo(posting);
        assertThat(documentRequest.at("/data/portfolio").isObject()).isTrue();
        replyDocument(posting, documentRequest.path("event_id").asText(), "DEVELOPER", "BACKEND", "pdf", null);
        assertEditLocked(user, posting);

        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(user, UserRole.APPLICANT, 0));
        try (Wire wire = connect(applicant)) {
            Rows before = rows();

            // when: 첫 질문 → 후속 질문 → 종료 → 리포트
            UUID first = start(wire.session(), wire.frames(), posting);
            JsonNode request = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, first);
            assertQuestionRequest(request, posting, "BACKEND");
            assertEditLocked(user, posting);
            for (int sequence = 1; sequence <= 2; sequence++) {
                request = answer(wire, applicant, first, request, sequence, Map.of());
                assertQuestionRequest(request, posting, "BACKEND");
            }
            completeReport(wire, applicant, first, request, 3, posting, 2);

            // then: 리포트가 HTTP로 조회되고 잠금은 그대로다.
            JsonNode firstDetail = get(headers, "/api/interviews/" + first);
            assertThat(firstDetail.at("/posting_public_id").asText()).isEqualTo(posting);
            assertThat(firstDetail.at("/report/skill_analysis/criteria_summary/logic/score").asInt()).isEqualTo(2);
            assertThat(get(headers, "/api/interviews/" + first + "/report").at("/skill_fit/skill_tags"))
                    .extracting(JsonNode::asText).containsExactly("Spring");
            Map<String, Object> firstReport = reportRow(first);
            assertEditLocked(user, posting);

            // when: 같은 공고 재면접
            UUID second = start(wire.session(), wire.frames(), posting);
            finishInterview(wire, applicant, second, posting, "BACKEND", 5);

            // then: 첫 기록은 그대로이고, 면접 때문에 늘어난 분석 행과 요청이 없다.
            assertThat(logicScore(second, user)).isEqualTo(5);
            assertThat(get(headers, "/api/interviews/" + first)).isEqualTo(firstDetail);
            assertThat(reportRow(first)).isEqualTo(firstReport);
            assertThat(get(headers, "/api/job-postings/" + posting + "/interviews")).hasSize(2);
            assertEditLocked(user, posting);
            assertThat(rows()).isEqualTo(before.withSessions(2));
            assertAiQueueEmpty();
        }
        assertDlqEmpty();
    }

    @Test
    @DisplayName("#261: 공고 없는 과거 세션과 인정된 성공이 없는 세션의 음성 답변은 STT를 부르기 전에 거절하고 과거 기록·리포트는 조회된다")
    void audioAnswer_RejectsSessionWithoutUsableAnalysisBeforeTranscribing() throws Exception {
        // given
        given(speechTranscriber.transcribe(any(), anyString(), anyString())).willReturn(new Transcription("음성 답변", 3.0));
        Applicant applicant = newApplicant();
        String notAnalyzed = newPosting(applicant);
        UUID withoutPosting = saveQuestionReadySession(applicant, null);
        UUID withoutSuccess = saveQuestionReadySession(applicant, notAnalyzed);
        InterviewSession completed = sessionRepository.save(InterviewSession.builder().applicant(applicant)
                .quarter("2026Q2").sessionStatus(InterviewSessionStatus.REPORT_COMPLETED).build());
        detailReports.save(DetailAnalysisReport.builder().applicant(applicant).interviewSession(completed)
                .skillAnalysis(evaluation(4)).cultureAnalysis(Map.of()).build());
        HttpHeaders headers = csrfHeaders(applicant);

        // when & then: 거절한 두 세션은 STT를 한 번도 부르지 않고 그대로 남는다.
        for (UUID sessionId : List.of(withoutPosting, withoutSuccess)) {
            var response = postAudioAnswer(headers, sessionId);
            verifyNoInteractions(speechTranscriber);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
            InterviewSession session = sessionRepository.findByInterviewSessionId(sessionId).orElseThrow();
            assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
            assertThat(session.getTranscript().get(0).answer()).isNull();
        }
        assertAiQueueEmpty();
        assertThat(get(headers, "/api/interviews/" + withoutPosting).path("status").asText()).isEqualTo("QUESTION_READY");
        assertThat(get(headers, "/api/interviews/" + completed.getInterviewSessionId())
                .at("/report/skill_analysis/criteria_summary/logic/score").asInt()).isEqualTo(4);
        assertThat(get(headers, "/api/interviews/" + completed.getInterviewSessionId() + "/report").isObject()).isTrue();

        // then: 분석이 인정된 공고의 세션은 STT를 한 번 부르고 다음 질문을 요청한다.
        String analyzed = newPosting(applicant);
        succeedAnalysis(applicant, analyzed, "DEVELOPER", "BACKEND");
        UUID usable = saveQuestionReadySession(applicant, analyzed);
        assertThat(postAudioAnswer(headers, usable).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(speechTranscriber, times(1)).transcribe(any(), anyString(), anyString());
        JsonNode next = nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, usable);
        assertQuestionRequest(next, analyzed, "BACKEND");
        assertThat(next.at("/data/last_interview/answer").asText()).isEqualTo("음성 답변");
    }

    /** 동시에 도착한 두 리포트 회신이 부딪힐 수 있는 행. 이름은 아직 없는 지원자 단위 리포트다. */
    enum MissingReport { TECHNICAL, CULTURE }

    @ParameterizedTest
    @EnumSource(MissingReport.class)
    @DisplayName("#261: 지원자 리포트가 없을 때 서로 다른 세션의 리포트 회신이 겹쳐도 둘 다 반영되고 DLQ로 가지 않는다")
    void concurrentReports_OfDifferentSessions_BothComplete(MissingReport missing) throws Exception {
        // given: 한쪽 리포트만 미리 저장해 두 회신이 나머지 한쪽에서만 겹치게 한다.
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        if (missing == MissingReport.TECHNICAL) {
            cultureReportRepository.save(CultureReport.builder().applicant(applicant)
                    .culturefitStyles(CulturefitStyle.STEADY_SUPPORTER).culturefitTag(List.of("주도성")).build());
        } else {
            technicalSkillReportRepository.save(TechnicalSkillReport.builder().applicant(applicant)
                    .job("DEVELOPER").role("BACKEND").skillTags(List.of("Java")).build());
        }
        UUID first = saveReportRequestedSession(applicant, posting);
        UUID second = saveReportRequestedSession(applicant, posting);

        // when: 첫 회신은 핸들러가 저장까지 마치고 커밋 전에 멈춘다. 둘째 회신은 실제 큐로 보낸다.
        inTransaction(() -> {
            reportHandler.handle(reportResult(applicant, first, 2, "Spring"));
            rabbit.convertAndSend(rabbitProperties.domainExchange(),
                    EventRoutingKeys.from(EventType.INTERVIEW_REPORT_COMPLETED), reportResult(applicant, second, 5, "Kafka"));
            awaitBlockedByCurrentTransaction();
        });

        // then
        awaitReportCompletedOrDeadLettered(second);
        assertDlqEmpty();
        assertThat(sessionStatus(first)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(sessionStatus(second)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(logicScore(first, applicant.getPublicId())).isEqualTo(2);
        assertThat(logicScore(second, applicant.getPublicId())).isEqualTo(5);
        assertThat(count("technical_skill_reports", applicant)).isEqualTo(1);
        assertThat(count("culture_reports", applicant)).isEqualTo(1);
        assertThat(technicalSkillReportRepository.findByApplicant_ApplicantId(applicant.getApplicantId()).orElseThrow()
                .getSkillTags()).containsExactly("Kafka");
    }

    @Test
    @DisplayName("#261: 같은 세션의 리포트 회신이 겹쳐 중복 수신돼도 행 하나로 갱신하고 DLQ로 가지 않는다")
    void concurrentReports_OfSameSession_UpdateOneRow() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        UUID sessionId = saveReportRequestedSession(applicant, posting);

        // when
        inTransaction(() -> {
            reportHandler.handle(reportResult(applicant, sessionId, 2, "Spring"));
            rabbit.convertAndSend(rabbitProperties.domainExchange(),
                    EventRoutingKeys.from(EventType.INTERVIEW_REPORT_COMPLETED), reportResult(applicant, sessionId, 5, "Spring"));
            awaitBlockedByCurrentTransaction();
        });

        // then
        await().atMost(Duration.ofSeconds(10)).until(() ->
                logicScore(sessionId, applicant.getPublicId()) == 5 || dlqMessageCount() > 0);
        assertDlqEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(count("detail_analysis_reports", applicant)).isEqualTo(1);
    }

    @Test
    @DisplayName("#261: 리포트 반영이 지원자 행을 잠그고 있어도 같은 구직자의 공고 등록과 면접 시작은 기다리지 않는다")
    void reportLock_DoesNotBlockPostingAndInterviewStart() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
        UUID reporting = saveReportRequestedSession(applicant, posting);

        try (Wire wire = connect(applicant)) {
            inTransaction(() -> {
                reportHandler.handle(reportResult(applicant, reporting, 3, "Spring"));

                // when & then: 다른 연결의 요청이 이 트랜잭션이 끝나기 전에 완료된다.
                assertThat(CompletableFuture.supplyAsync(() -> savePosting(applicant)))
                        .succeedsWithin(Duration.ofSeconds(5));
                wire.session().send("/app/interviews/start",
                        Map.of("interview_type", "TECHNICAL", "posting_public_id", posting));
                await().atMost(Duration.ofSeconds(5)).until(() -> !wire.frames().isEmpty());
            });
            UUID started = started(wire.frames());
            assertQuestionRequest(nextRequest(EventType.INTERVIEW_QUESTION_REQUESTED, started), posting, "BACKEND");
        }
        assertThat(sessionStatus(reporting)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
    }

    @Test
    @DisplayName("#280: 세션 변경이 커밋되는 사이에 도착한 질문 회신은 기다렸다가 반영되고 DLQ로 가지 않는다")
    void questionReply_WaitsForConcurrentUpdateAndDoesNotGoToDlq() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
        UUID sessionId = saveSession(applicant, posting, InterviewSessionStatus.WAITING_FOR_QUESTION,
                new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변"));

        // when
        inTransaction(() -> {
            updateSessionVersion(sessionId);
            sendResult(EventType.INTERVIEW_QUESTION_GENERATED, new InterviewQuestionGeneratedData(
                    applicant.getApplicantId(), sessionId, "S_02_00", 2, "둘째 질문"), UUID.randomUUID().toString());
            awaitBlockedByCurrentTransaction();
        });

        // then
        awaitStatusOrDeadLettered(sessionId, InterviewSessionStatus.QUESTION_READY);
        assertDlqEmpty();
        InterviewSession session = sessionRepository.findByInterviewSessionId(sessionId).orElseThrow();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
        assertThat(session.getTranscript()).containsExactly(
                new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변"),
                InterviewTurnDTO.questionOnly("S_02_00", 2, "둘째 질문"));
    }

    @Test
    @DisplayName("#280: 세션 변경이 커밋되는 사이에 도착한 스크립트 저장 회신은 기다렸다가 반영되고 DLQ로 가지 않는다")
    void transcriptSavedReply_WaitsForConcurrentUpdateAndDoesNotGoToDlq() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveSession(applicant, newPosting(applicant), InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED,
                new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변"));

        // when
        inTransaction(() -> {
            updateSessionVersion(sessionId);
            sendResult(EventType.INTERVIEW_TRANSCRIPT_SAVED,
                    new InterviewTranscriptSavedData(applicant.getApplicantId(), sessionId, true),
                    UUID.randomUUID().toString());
            awaitBlockedByCurrentTransaction();
        });

        // then
        awaitStatusOrDeadLettered(sessionId, InterviewSessionStatus.REPORT_REQUESTED);
        assertDlqEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        nextRequest(EventType.INTERVIEW_REPORT_REQUESTED, sessionId);
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 세션 변경이 커밋되는 사이에 도착한 리포트 회신은 기다렸다가 반영되고 DLQ로 가지 않는다")
    void reportReply_WaitsForConcurrentUpdateAndDoesNotGoToDlq() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveReportRequestedSession(applicant, newPosting(applicant));

        // when
        inTransaction(() -> {
            updateSessionVersion(sessionId);
            rabbit.convertAndSend(rabbitProperties.domainExchange(),
                    EventRoutingKeys.from(EventType.INTERVIEW_REPORT_COMPLETED), reportResult(applicant, sessionId, 4, "Spring"));
            awaitBlockedByCurrentTransaction();
        });

        // then
        awaitReportCompletedOrDeadLettered(sessionId);
        assertDlqEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(logicScore(sessionId, applicant.getPublicId())).isEqualTo(4);
    }

    @Test
    @DisplayName("#280: 실패한 면접을 HTTP로 다시 제출한 뒤 이전 시도의 리포트가 늦게 오면 완료하고, 뒤이은 저장 회신은 무시한다")
    void resubmission_AcceptsLateReportFromPreviousAttempt() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveFailedSession(applicant, newPosting(applicant), LocalDateTime.now().minusHours(1));

        // when: 재제출하면 스크립트 저장부터 다시 요청한다
        ResponseEntity<JsonNode> response = submit(applicant, sessionId);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/data/status").asText()).isEqualTo("TRANSCRIPT_SAVE_REQUESTED");
        nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId);

        // when: 이전 시도의 리포트가 온다
        sendReport(applicant, sessionId, 4);

        // then
        awaitReportCompletedOrDeadLettered(sessionId);
        assertDlqEmpty();
        assertThat(logicScore(sessionId, applicant.getPublicId())).isEqualTo(4);

        // when: 저장 회신이 뒤따른다. 다음 리포트가 반영되면 먼저 보낸 저장 회신의 처리도 끝난 것이다.
        sendResult(EventType.INTERVIEW_TRANSCRIPT_SAVED,
                new InterviewTranscriptSavedData(applicant.getApplicantId(), sessionId, true), UUID.randomUUID().toString());
        sendReport(applicant, sessionId, 5);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                logicScore(sessionId, applicant.getPublicId()) == 5 || dlqMessageCount() > 0);

        // then
        assertDlqEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(count("detail_analysis_reports", applicant)).isEqualTo(1);
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 질문 단계에서 실패한 면접의 제출은 HTTP 409로 거절하고 아무것도 요청하지 않는다")
    void resubmission_RejectsSessionFailedBeforeSubmission() {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveSession(applicant, newPosting(applicant), InterviewSessionStatus.FAILED);

        // when
        ResponseEntity<JsonNode> response = submit(applicant, sessionId);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("INTERVIEW_NOT_SUBMITTABLE");
        assertThat(response.getBody().path("message").asText())
                .isEqualTo("질문을 받지 못해 끝난 면접입니다. 새 면접을 시작해 주세요.");
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.FAILED);
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 이미 제출한 면접을 다시 제출하면 HTTP 409로 거절하고 아무것도 요청하지 않는다")
    void resubmission_RejectsAlreadySubmittedSession() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveSubmittedSession(applicant);

        // when
        ResponseEntity<JsonNode> response = submit(applicant, sessionId);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("INTERVIEW_ANALYSIS_ALREADY_REQUESTED");
        assertThat(sessionStatus(sessionId)).isEqualTo(TRANSCRIPT_SAVE_REQUESTED);
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 실패한 면접의 공고는 삭제할 수 있고, 늦은 질문과 저장 회신은 무시하며 늦은 리포트는 저장한다")
    void deletePosting_AllowsFailedInterview() {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        UUID sessionId = saveFailedSession(applicant, posting, LocalDateTime.now().minusHours(1));

        // when
        postings.delete(applicant.getPublicId(), posting);
        sendResult(EventType.INTERVIEW_QUESTION_GENERATED, new InterviewQuestionGeneratedData(
                applicant.getApplicantId(), sessionId, "S_02_00", 2, "늦은 질문"), UUID.randomUUID().toString());
        sendResult(EventType.INTERVIEW_TRANSCRIPT_SAVED,
                new InterviewTranscriptSavedData(applicant.getApplicantId(), sessionId, false), UUID.randomUUID().toString());
        sendReport(applicant, sessionId, 4);

        // then
        awaitReportCompletedOrDeadLettered(sessionId);
        assertDlqEmpty();
        InterviewSession session = sessionRepository.findByInterviewSessionId(sessionId).orElseThrow();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(session.getTranscript()).hasSize(1);
        assertThat(logicScore(sessionId, applicant.getPublicId())).isEqualTo(4);
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 두 서버가 같은 세션을 동시에 재요청해도 AI 큐에는 한 번만 발행된다")
    void recoverStalled_ConcurrentServersPublishOnce() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID sessionId = saveSubmittedSession(applicant);
        List<CompletableFuture<RecoveryResult>> servers = new ArrayList<>();

        // when: 두 서버가 모두 후보로 고른 뒤 같은 행의 잠금을 기다리게 한다
        inTransaction(() -> {
            jdbcTemplate.queryForList("select 1 from interview_sessions where interview_session_id = ? for update", sessionId);
            for (int i = 0; i < 2; i++) {
                servers.add(CompletableFuture.supplyAsync(() -> recover(sessionId, TRANSCRIPT_SAVE_REQUESTED)));
            }
            await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where wait_event_type = 'Lock'", Integer.class) == 2);
        });

        // then
        assertThat(servers).extracting(server -> server.get(10, TimeUnit.SECONDS))
                .containsExactlyInAnyOrder(RecoveryResult.RETRIED, RecoveryResult.SKIPPED);
        nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId);
        assertAiQueueEmpty();
        assertThat(sessionRepository.findByInterviewSessionId(sessionId).orElseThrow().getAiRequestAttempts()).isEqualTo(2);
    }

    @Test
    @DisplayName("#280: 회신 처리가 먼저 잠그면 재요청하지 않고, 재요청이 먼저 잠그면 회신은 기다렸다가 반영된다")
    void recoverStalled_ReplyAndRetryRace_KeepsReply() throws Exception {
        // given
        Applicant applicant = newApplicant();
        UUID replyFirst = saveSubmittedSession(applicant);
        UUID retryFirst = saveSubmittedSession(applicant);
        List<CompletableFuture<RecoveryResult>> server = new ArrayList<>();

        // when: 회신이 먼저
        inTransaction(() -> {
            flow.handleTranscriptSaved(new InterviewTranscriptSavedData(applicant.getApplicantId(), replyFirst, true));
            server.add(CompletableFuture.supplyAsync(() -> recover(replyFirst, TRANSCRIPT_SAVE_REQUESTED)));
            awaitBlockedByCurrentTransaction();
        });

        // then
        assertThat(server.get(0).get(10, TimeUnit.SECONDS)).isEqualTo(RecoveryResult.SKIPPED);
        assertThat(sessionStatus(replyFirst)).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        nextRequest(EventType.INTERVIEW_REPORT_REQUESTED, replyFirst);
        assertAiQueueEmpty();

        // when: 재요청이 먼저
        inTransaction(() -> {
            assertThat(recover(retryFirst, TRANSCRIPT_SAVE_REQUESTED)).isEqualTo(RecoveryResult.RETRIED);
            sendTranscriptSaved(applicant, retryFirst, true);
            awaitBlockedByCurrentTransaction();
        });

        // then
        awaitStatusOrDeadLettered(retryFirst, InterviewSessionStatus.REPORT_REQUESTED);
        assertDlqEmpty();
        assertThat(sessionStatus(retryFirst)).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        // 재요청은 이 트랜잭션이, 리포트 요청은 리스너가 커밋한 뒤 발행하므로 큐에 들어가는 순서는 정해지지 않는다.
        assertThat(List.of(nextEventType(), nextEventType())).containsExactlyInAnyOrder(
                "INTERVIEW_TRANSCRIPT_SAVE_REQUESTED", "INTERVIEW_REPORT_REQUESTED");
        assertAiQueueEmpty();
    }

    @Test
    @DisplayName("#280: 재요청 뒤 질문, 저장, 리포트 회신이 두 번씩 와도 문답과 리포트는 하나이고 DLQ는 비어 있다")
    void recoverStalled_DuplicateRepliesAfterRetry_AreIgnored() throws Exception {
        // given
        Applicant applicant = newApplicant();
        String posting = newPosting(applicant);
        succeedAnalysis(applicant, posting, "DEVELOPER", "BACKEND");
        UUID sessionId = flow.startInterview(applicant.getPublicId(), new InterviewStartRequest("TECHNICAL", posting))
                .interviewSessionId();

        // when & then: 질문
        assertRetriedWithSameData(sessionId, WAITING_FOR_QUESTION, EventType.INTERVIEW_QUESTION_REQUESTED);
        for (int i = 0; i < 2; i++) {
            sendResult(EventType.INTERVIEW_QUESTION_GENERATED, new InterviewQuestionGeneratedData(
                    applicant.getApplicantId(), sessionId, "E_01_00", 1, "종료"), UUID.randomUUID().toString());
        }
        awaitStatusOrDeadLettered(sessionId, InterviewSessionStatus.FINISHED);

        // 스크립트 저장
        flow.requestAnalysis(sessionId, applicant.getPublicId());
        assertRetriedWithSameData(sessionId, TRANSCRIPT_SAVE_REQUESTED, EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED);
        sendTranscriptSaved(applicant, sessionId, true);
        sendTranscriptSaved(applicant, sessionId, true);
        awaitStatusOrDeadLettered(sessionId, InterviewSessionStatus.REPORT_REQUESTED);

        // 리포트. 두 번째 리포트가 반영되면 앞서 보낸 회신의 처리도 모두 끝난 것이다.
        assertRetriedWithSameData(sessionId, REPORT_REQUESTED, EventType.INTERVIEW_REPORT_REQUESTED);
        sendReport(applicant, sessionId, 4);
        awaitReportCompletedOrDeadLettered(sessionId);
        sendReport(applicant, sessionId, 5);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                logicScore(sessionId, applicant.getPublicId()) == 5 || dlqMessageCount() > 0);

        assertDlqEmpty();
        assertAiQueueEmpty();
        InterviewSession session = sessionRepository.findByInterviewSessionId(sessionId).orElseThrow();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(session.getTranscript()).hasSize(1);
        assertThat(count("detail_analysis_reports", applicant)).isEqualTo(1);
    }

    @Test
    @DisplayName("#280: saved=false 회신은 DLQ로 가지 않고 세션이 계속 기다리며, 시간이 지나면 스케줄러가 다시 요청하고 끝내 FAILED로 바꾼다")
    void savedFalse_IsAckedAndRetriedOnSchedule() throws Exception {
        // given: 다른 테스트가 남긴 세션은 재요청 대상이 되지 않게 한다
        jdbcTemplate.update("update interview_sessions set ai_last_requested_at = ?", LocalDateTime.now());
        Applicant applicant = newApplicant();
        UUID sessionId = saveSubmittedSession(applicant);
        List<Duration> waits = List.of(Duration.ofHours(1), Duration.ofHours(1));
        InterviewRecoveryScheduler scheduler = new InterviewRecoveryScheduler(flow, sessionRepository, meterRegistry,
                new InterviewRecoveryScheduler.Settings(Duration.ofMinutes(1), waits, waits, waits));
        long failedReplies = failedTranscriptSaveReplies();

        // when
        sendTranscriptSaved(applicant, sessionId, false);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                failedTranscriptSaveReplies() == failedReplies + 1 || dlqMessageCount() > 0);
        scheduler.scan();

        // then: 아직 기다리는 중이다
        assertDlqEmpty();
        assertAiQueueEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(TRANSCRIPT_SAVE_REQUESTED);

        // when & then: 시간이 지나면 다시 요청한다
        makeOverdue(sessionId);
        scheduler.scan();
        nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId);
        scheduler.scan();
        assertAiQueueEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(TRANSCRIPT_SAVE_REQUESTED);

        // when & then: 마지막 대기 시간도 지나면 실패로 끝난다
        makeOverdue(sessionId);
        scheduler.scan();
        assertAiQueueEmpty();
        assertThat(sessionStatus(sessionId)).isEqualTo(InterviewSessionStatus.FAILED);
        assertThat(recoveryCount("retried")).isEqualTo(1);
        assertThat(recoveryCount("failed")).isEqualTo(1);
    }

    /** 방금 결과를 제출해 스크립트 저장 회신을 기다리는 세션. 최초 요청 메시지는 큐에 남기지 않는다. */
    private UUID saveSubmittedSession(Applicant applicant) throws Exception {
        UUID sessionId = saveSession(applicant, newPosting(applicant), InterviewSessionStatus.FINISHED,
                new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변"));
        flow.requestAnalysis(sessionId, applicant.getPublicId());
        nextRequest(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, sessionId);
        return sessionId;
    }

    /** 대기 시간이 지난 시점의 재요청. 실제로 기다리지 않도록 미래 시각을 넘긴다. */
    private RecoveryResult recover(UUID sessionId, InterviewSessionStatus expected) {
        List<Duration> waits = List.of(Duration.ofMinutes(10), Duration.ofMinutes(10));
        return flow.recoverStalled(sessionId, expected, waits, LocalDateTime.now().plusMinutes(11));
    }

    /** 큐에 있는 최초 요청과 재요청의 data가 같은지 확인한다. */
    private void assertRetriedWithSameData(UUID sessionId, InterviewSessionStatus status, EventType type) throws Exception {
        JsonNode first = nextRequest(type, sessionId);
        assertThat(recover(sessionId, status)).isEqualTo(RecoveryResult.RETRIED);
        JsonNode retried = nextRequest(type, sessionId);
        assertThat(retried.path("data")).isEqualTo(first.path("data"));
        assertThat(retried.path("event_id")).isNotEqualTo(first.path("event_id"));
    }

    private void sendTranscriptSaved(Applicant applicant, UUID sessionId, boolean saved) {
        sendResult(EventType.INTERVIEW_TRANSCRIPT_SAVED,
                new InterviewTranscriptSavedData(applicant.getApplicantId(), sessionId, saved), UUID.randomUUID().toString());
    }

    private String nextEventType() throws Exception {
        var message = rabbit.receive(rabbitProperties.aiQueue(), 10_000);
        assertThat(message).isNotNull();
        return objectMapper.readTree(message.getBody()).path("event_type").asText();
    }

    private void makeOverdue(UUID sessionId) {
        jdbcTemplate.update("update interview_sessions set ai_last_requested_at = ? where interview_session_id = ?",
                LocalDateTime.now().minusHours(2), sessionId);
    }

    private long failedTranscriptSaveReplies() {
        var timer = meterRegistry.find("weiver.ai.roundtrip")
                .tags("flow", "interview_transcript_save", "outcome", "failed").timer();
        return timer == null ? 0 : timer.count();
    }

    private double recoveryCount(String result) {
        return meterRegistry.get("weiver.interview.recovery")
                .tags("flow", "interview_transcript_save", "result", result).counter().count();
    }

    private ResponseEntity<JsonNode> submit(Applicant applicant, UUID sessionId) {
        return http.exchange("/api/interviews/" + sessionId + "/analysis", HttpMethod.POST,
                new HttpEntity<>(csrfHeaders(applicant)), JsonNode.class);
    }

    private void sendReport(Applicant applicant, UUID sessionId, int score) {
        rabbit.convertAndSend(rabbitProperties.domainExchange(),
                EventRoutingKeys.from(EventType.INTERVIEW_REPORT_COMPLETED), reportResult(applicant, sessionId, score, "Spring"));
    }

    /** 리포트까지 요청했지만 실패로 끝난 세션. */
    private UUID saveFailedSession(Applicant applicant, String posting, LocalDateTime requestedAt) {
        return sessionRepository.save(InterviewSession.builder().applicant(applicant).jobPosting(posting(posting))
                .quarter("2026Q2").sessionStatus(InterviewSessionStatus.FAILED)
                .transcript(List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")))
                .transcriptSaveRequestedAt(requestedAt).reportRequestedAt(requestedAt).build()).getInterviewSessionId();
    }

    /** 현재 트랜잭션에서 세션 행을 바꿔, 커밋 전까지 다른 변경이 진행 중인 상태를 만든다. */
    private void updateSessionVersion(UUID sessionId) {
        assertThat(jdbcTemplate.update(
                "update interview_sessions set version = version + 1 where interview_session_id = ?", sessionId)).isEqualTo(1);
    }

    private UUID saveReportRequestedSession(Applicant applicant, String posting) {
        return sessionRepository.save(InterviewSession.builder().applicant(applicant).jobPosting(posting(posting))
                .quarter("2026Q2").sessionStatus(InterviewSessionStatus.REPORT_REQUESTED).build()).getInterviewSessionId();
    }

    private EventEnvelope<JsonNode> reportResult(Applicant applicant, UUID sessionId, int score, String skillTag) {
        return reportResult(applicant, sessionId, score, List.of(skillTag));
    }

    private EventEnvelope<JsonNode> reportResult(Applicant applicant, UUID sessionId, int score, List<String> skillTags) {
        return EventEnvelope.result(EventType.INTERVIEW_REPORT_COMPLETED,
                objectMapper.valueToTree(new InterviewReportCompletedData(applicant.getApplicantId(), sessionId, "홍길동",
                        skillTags, List.of(), evaluation(score), CULTUREFIT, null)),
                UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    /** 다른 연결 하나가 현재 트랜잭션이 쥔 잠금을 기다릴 때까지 대기한다. 조회는 Awaitility의 별도 연결로 한다. */
    private void awaitBlockedByCurrentTransaction() {
        Integer holder = jdbcTemplate.queryForObject("select pg_backend_pid()", Integer.class);
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject("""
                select count(*) from pg_stat_activity
                where wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))
                """, Integer.class, holder) == 1);
    }

    private void awaitReportCompletedOrDeadLettered(UUID sessionId) {
        awaitStatusOrDeadLettered(sessionId, InterviewSessionStatus.REPORT_COMPLETED);
    }

    private void awaitStatusOrDeadLettered(UUID sessionId, InterviewSessionStatus status) {
        await().atMost(Duration.ofSeconds(10)).until(() ->
                sessionStatus(sessionId) == status || dlqMessageCount() > 0);
    }

    private InterviewSessionStatus sessionStatus(UUID sessionId) {
        return sessionRepository.findByInterviewSessionId(sessionId).orElseThrow().getSessionStatus();
    }

    private long dlqMessageCount() {
        return rabbit.execute(channel -> channel.messageCount(rabbitProperties.springDlq()));
    }

    private void assertDlqEmpty() {
        assertThat(rabbit.receive(rabbitProperties.springDlq(), 300)).as("DLQ").isNull();
    }

    /** 서류 분석 성공 뒤에는 공고, 이력서, 자기소개서, 포트폴리오를 고칠 수 없고 분석도 다시 요청할 수 없다. */
    private void assertEditLocked(String user, String posting) {
        assertBusiness(() -> postings.update(user, posting,
                new ApplicantJobPostingUpdateRequestDTO("새 회사", null, null, null, false)), ErrorCode.POSTING_JD_LOCKED);
        assertBusiness(() -> resumeItems.addEducation(ResumeScope.application(user, posting), education("새 대학교")),
                ErrorCode.POSTING_DOCUMENTS_LOCKED);
        assertBusiness(() -> essays.saveFinal(user, posting, essay("새 동기")), ErrorCode.POSTING_DOCUMENTS_LOCKED);
        assertBusiness(() -> portfolios.update(user, posting, "새 제목", null), ErrorCode.POSTING_DOCUMENTS_LOCKED);
        assertBusiness(() -> portfolios.delete(user, posting), ErrorCode.POSTING_DOCUMENTS_LOCKED);
        assertBusiness(() -> analysisRequests.request(user, posting), ErrorCode.POSTING_ANALYSIS_ALREADY_COMPLETED);
    }

    private HttpHeaders csrfHeaders(Applicant applicant) {
        HttpCookie csrf = cookie(http.getForEntity("/api/auth/csrf", JsonNode.class).getHeaders(), "XSRF-TOKEN");
        var headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        headers.setBearerAuth(tokens.createAccessToken(applicant.getPublicId(), UserRole.APPLICANT, 0));
        return headers;
    }

    /** 첫 질문(S_01_00)에 녹음 파일로 답한다. */
    private ResponseEntity<JsonNode> postAudioAnswer(HttpHeaders headers, UUID sessionId) {
        var fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(MediaType.parseMediaType("audio/webm"));
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new HttpEntity<>(new ByteArrayResource(new byte[]{1, 2, 3}) {
            @Override
            public String getFilename() {
                return "answer.webm";
            }
        }, fileHeaders));
        body.add("question_code", "S_01_00");
        body.add("sequence", "1");
        var multipart = new HttpHeaders();
        multipart.addAll(headers);
        multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
        return http.exchange("/api/interviews/" + sessionId + "/answers/audio", HttpMethod.POST,
                new HttpEntity<>(body, multipart), JsonNode.class);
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

    private List<String> skillTags(HttpHeaders headers, UUID sessionId) {
        return objectMapper.convertValue(
                get(headers, "/api/interviews/" + sessionId + "/report").at("/skill_fit/skill_tags"),
                new TypeReference<List<String>>() {
                });
    }

    private String storedSkillTags(UUID sessionId) {
        return jdbcTemplate.queryForObject(
                "select skill_tags::text from detail_analysis_reports where interview_session_id = ?", String.class, sessionId);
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

    // ===================== 공고별 분석 준비 =====================

    private Applicant newApplicant() {
        return applicantRepository.save(Applicant.builder()
                .email(UUID.randomUUID() + "@weiver.com").name("홍길동").status(ApplicantStatus.ACTIVE).build());
    }

    private String savePosting(Applicant applicant) {
        return postings.create(applicant.getPublicId(), postingRequest("회사")).postingPublicId();
    }

    /** 필수 서류(이력서, 자기소개서 최종본)까지 있어 '분석하기'를 누를 수 있는 공고. */
    private String newPosting(Applicant applicant) {
        String posting = savePosting(applicant);
        resumes.createApplicationResume(applicant.getPublicId(), posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        essays.saveFinal(applicant.getPublicId(), posting, essay("지원 동기"));
        return posting;
    }

    private void attachPortfolio(String applicantPublicId, String posting) {
        given(s3Service.privateUpload(any(), eq("portfolios"), anyString())).willReturn("portfolios/a.pdf");
        given(s3Service.resolveObjectLocation(anyString())).willAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        portfolios.create(applicantPublicId, posting, "포트폴리오",
                new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.4 a".getBytes(StandardCharsets.US_ASCII)));
    }

    private ApplicantJobPosting posting(String postingPublicId) {
        return postingRepository.findById(postingIdOf(postingPublicId)).orElseThrow();
    }

    private void prepare(Applicant applicant, String posting, BlockedState state) throws Exception {
        switch (state) {
            case NOT_STARTED -> { }
            case JD_IN_PROGRESS -> requestJd(applicant, posting);
            case JD_FAILED -> replyJd(applicant, posting, requestJd(applicant, posting), Map.of("outcome", "FAILED",
                    "error", Map.of("stage", "JD", "code", "INTERNAL")));
            case JD_INSUFFICIENT -> replyJd(applicant, posting, requestJd(applicant, posting),
                    Map.of("outcome", "SUCCEEDED", "jd_status", "INSUFFICIENT"));
            case DOCUMENT_IN_PROGRESS -> requestDocument(applicant, posting);
            case DOCUMENT_FAILED -> failDocument(posting, requestDocument(applicant, posting));
            case PORTFOLIO_FAILED -> {
                attachPortfolio(applicant.getPublicId(), posting);
                replyDocument(posting, requestDocument(applicant, posting), "DEVELOPER", "BACKEND", "unavailable", "FILE_ERROR");
            }
            case JOB_MISSING -> replyDocument(posting, requestDocument(applicant, posting), null, "BACKEND", "none", null);
            case ROLE_MISSING -> replyDocument(posting, requestDocument(applicant, posting), "DEVELOPER", " ", "none", null);
        }
    }

    /** 실제 '분석하기'. AI 큐에 나간 JD 요청의 event_id를 돌려준다. */
    private String requestJd(Applicant applicant, String posting) throws Exception {
        analysisRequests.request(applicant.getPublicId(), posting);
        return nextJd(posting).path("event_id").asText();
    }

    /** '분석하기' 뒤 JD가 성공해 서버가 서류 분석을 요청한 상태. 서류 요청의 event_id를 돌려준다. */
    private String requestDocument(Applicant applicant, String posting) throws Exception {
        return documentRequestAfterJd(applicant, posting, requestJd(applicant, posting));
    }

    private String documentRequestAfterJd(Applicant applicant, String posting, String jdEventId) throws Exception {
        replyJd(applicant, posting, jdEventId, JD_SUCCESS);
        JsonNode request = nextMessage(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED);
        assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(posting);
        return request.path("event_id").asText();
    }

    /** 포트폴리오 없는 공고의 분석을 성공까지 진행한다. */
    private void succeedAnalysis(Applicant applicant, String posting, String job, String role) throws Exception {
        replyDocument(posting, requestDocument(applicant, posting), job, role, "none", null);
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
        return saveSession(applicant, postingPublicId, InterviewSessionStatus.QUESTION_READY,
                InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문"));
    }

    private UUID saveSession(Applicant applicant, String postingPublicId, InterviewSessionStatus status,
                             InterviewTurnDTO... turns) {
        return sessionRepository.save(InterviewSession.builder().applicant(applicant)
                .jobPosting(postingPublicId == null ? null : posting(postingPublicId))
                .quarter("2026Q2").sessionStatus(status).transcript(List.of(turns)).build())
                .getInterviewSessionId();
    }

    // ===================== 면접 진행과 단언 =====================

    /** 인증한 STOMP 연결 하나와 그 연결이 받은 면접 메시지. */
    private record Wire(WebSocketStompClient client, StompSession session, LinkedBlockingQueue<JsonNode> frames)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                if (session.isConnected()) {
                    session.disconnect();
                }
            } finally {
                client.stop();
            }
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
        assertQuestionRequest(request, posting, "DEVELOPER", role);
    }

    private void assertQuestionRequest(JsonNode request, String posting, String job, String role) {
        assertThat(request.at("/data/posting_public_id").asText()).isEqualTo(posting);
        assertThat(request.at("/data/job").asText()).isEqualTo(job);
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
