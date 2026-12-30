package com.weiver.auth.controller;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.repository.ApplicantDataDeletionRepository;
import com.weiver.applicant.service.ApplicantDataDeletionService;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.Status;
import com.weiver.auth.domain.ApplicantKakaoAccount;
import com.weiver.auth.repository.ApplicantEmailSendLimitRepository;
import com.weiver.auth.repository.ApplicantEmailVerificationRepository;
import com.weiver.auth.repository.ApplicantPasswordReauthTokenRepository;
import com.weiver.auth.repository.ApplicantSignupTokenRepository;
import com.weiver.auth.repository.LoginAttemptRepository;
import com.weiver.auth.service.ApplicantAuthService;
import com.weiver.auth.service.ApplicantVerificationCodeGenerator;
import com.weiver.auth.service.AuthServiceImpl;
import com.weiver.auth.service.EmailVerificationService;
import com.weiver.company.domain.Company;
import com.weiver.company.type.CompanyType;
import com.weiver.company.type.DecisionMaking;
import com.weiver.company.type.OperationStyle;
import com.weiver.company.type.RoleDefinition;
import com.weiver.company.type.WorkPace;
import com.weiver.essay.domain.ApplicantJobPostingEssay;
import com.weiver.essay.domain.EssayAnswer;
import com.weiver.essay.domain.EssayQuestion;
import com.weiver.global.common.UserRole;
import com.weiver.global.config.CorsConfig;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.config.SecurityConfig;
import com.weiver.global.config.SwaggerConfig;
import com.weiver.global.exception.handler.GlobalExceptionHandler;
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
import com.weiver.global.speech.config.SpeechProperties;
import com.weiver.inquiry.domain.Inquiry;
import com.weiver.interview.domain.InterviewErrorReport;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.type.JobPostingStatus;
import com.weiver.matching.domain.MatchResult;
import com.weiver.notification.domain.Notification;
import com.weiver.notification.type.NotificationType;
import com.weiver.portfolio.domain.ApplicationPortfolio;
import com.weiver.portfolio.domain.Portfolio;
import io.awspring.cloud.s3.S3Template;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.Duration;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * #216: 회원 탈퇴가 지원자 데이터와 S3 파일을 지우는지 실제 HTTP·보안 필터·PostgreSQL·Redis로 확인한다.
 * S3만 대역({@link S3Template})으로 두고 어떤 버킷과 키를 지우는지 본다.
 *
 * <p>지울 테이블은 DB의 외래 키 정보로 찾는다. 지원자를 참조하는 테이블이 늘면 준비 데이터({@link #seed})에
 * 행이 없다는 단언이 먼저 실패하므로, 준비 데이터와 삭제 코드에 함께 추가한다.
 */
@SpringBootTest(classes = ApplicantWithdrawalHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/applicant-withdrawal-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.cloud.aws.s3.bucket.public=test-public-bucket",
                "spring.cloud.aws.s3.bucket.private=test-private-bucket",
                "spring.data.redis.repositories.enabled=false",
                "weiver.auth.test-email-bypass.enabled=true",
                "jwt.secret=applicant-withdrawal-http-test-signing-key-0123",
                "jwt.access-token-expiration=600000",
                "jwt.refresh-token-expiration=1200000",
                "cookie.refresh-token.name=refreshToken",
                "cookie.refresh-token.path=/",
                "cookie.refresh-token.secure=false",
                "cookie.refresh-token.same-site=Lax",
                "cookie.refresh-token.max-age=1200",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class ApplicantWithdrawalHttpTest {

    private static final String AUTH = "/api/auth/applicants";
    private static final String PUBLIC_BUCKET = "test-public-bucket";
    private static final String PRIVATE_BUCKET = "test-private-bucket";
    private static final String PASSWORD = "Password123!";
    private static final String KAKAO_TABLE = "applicant_kakao_accounts";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @EnableConfigurationProperties(SpeechProperties.class)
    @Import({ApplicantAuthController.class, ApplicantAuthService.class, AuthController.class, AuthServiceImpl.class,
            ApplicantDataDeletionService.class, ApplicantDataDeletionRepository.class, S3Service.class,
            ApplicantProvider.class, ApplicantVerificationCodeGenerator.class,
            ApplicantEmailVerificationRepository.class, ApplicantSignupTokenRepository.class,
            ApplicantPasswordReauthTokenRepository.class, ApplicantEmailSendLimitRepository.class,
            LoginAttemptRepository.class, RefreshTokenRepository.class, TokenVersionRepository.class,
            BlacklistTokenRepository.class, GlobalExceptionHandler.class, CookieProvider.class, RefreshTokenCookieResolver.class,
            JpaAuditingConfig.class, QueryDslConfig.class, SecurityConfig.class, CorsConfig.class,
            SwaggerConfig.class, CsrfCookieFilter.class, JwtAuthenticationFilter.class, JwtTokenProvider.class,
            BearerTokenResolver.class, SecurityErrorResponseWriter.class})
    static class HttpTestConfig {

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
    }

    @Autowired private TestRestTemplate http;
    @Autowired private EntityManager em;
    @Autowired private TransactionTemplate tx;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ApplicantDataDeletionService deletionService;

    @MockitoBean private S3Template s3Template;
    @MockitoBean private EmailVerificationService emailVerificationService;
    @MockitoSpyBean private TokenVersionRepository tokenVersions;

    private final List<String> deletedObjects = new CopyOnWriteArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final List<Logger> loggers = List.of(
            (Logger) LoggerFactory.getLogger(ApplicantDataDeletionService.class),
            (Logger) LoggerFactory.getLogger(S3Service.class));

    @BeforeEach
    void captureLogs() {
        logs.start();
        loggers.forEach(logger -> {
            logger.setLevel(Level.INFO);
            logger.addAppender(logs);
        });
    }

    @AfterEach
    void stopCapturingLogs() {
        loggers.forEach(logger -> {
            logger.detachAppender(logs);
            logger.setLevel(null);
        });
    }

    @BeforeEach
    void recordDeletedObjects() {
        deletedObjects.clear();
        doAnswer(invocation -> {
            deletedObjects.add(invocation.getArgument(0) + "/" + invocation.getArgument(1));
            return null;
        }).when(s3Template).deleteObject(anyString(), anyString());
    }

    @Test
    @DisplayName("탈퇴하면 지원자를 직접·간접으로 참조하는 모든 행과 S3 파일을 지우고, 다른 지원자의 데이터는 그대로 둔다")
    void withdrawDeletesEveryRowAndFileOfTheApplicantOnly() {
        // given
        Member leaver = signup("leaver@weiver.test");
        Member stayer = signup("stayer@weiver.test");
        Seeded seeded = seed(leaver, "leaver");
        seed(stayer, "stayer");
        Set<String> tables = tablesReferencingApplicant();
        Map<String, List<String>> before = allRows();
        Map<String, List<String>> owned = ownedRows(tables, leaver.id());

        assertThat(tables).as("지원자 번호 컬럼이 있는 테이블은 모두 외래 키로 찾아져야 한다")
                .containsAll(jdbc.queryForList("""
                        SELECT table_name FROM information_schema.columns
                        WHERE table_schema = 'public' AND column_name = 'applicant_id'
                        """, String.class));
        owned.forEach((table, rows) -> {
            // 카카오 연결 회원은 이 API로 탈퇴할 수 없어 별도 테스트에서 본다.
            if (!table.equals(KAKAO_TABLE)) {
                assertThat(rows).as("준비 데이터가 없는 테이블: " + table).isNotEmpty();
            }
        });

        // S3를 부르는 시점에는 이미 커밋돼 다른 커넥션에서도 지원자가 보이지 않아야 한다.
        List<Integer> visibleApplicants = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            deletedObjects.add(invocation.getArgument(0) + "/" + invocation.getArgument(1));
            visibleApplicants.add(CompletableFuture.supplyAsync(() -> countApplicants(leaver.id())).join());
            return null;
        }).when(s3Template).deleteObject(anyString(), anyString());

        // when
        ResponseEntity<JsonNode> response = withdraw(leaver);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ownedRows(tables, leaver.id()).forEach((table, rows) -> assertThat(rows).as(table).isEmpty());
        Map<String, List<String>> after = allRows();
        before.forEach((table, rows) -> {
            List<String> expected = new ArrayList<>(rows);
            expected.removeAll(owned.getOrDefault(table, List.of()));
            assertThat(after.get(table)).as(table).containsExactlyInAnyOrderElementsOf(expected);
        });
        assertThat(deletedObjects).containsExactlyInAnyOrder(
                PUBLIC_BUCKET + "/profiles/leaver.png",
                PRIVATE_BUCKET + "/portfolios/leaver-common.pdf",
                PRIVATE_BUCKET + "/portfolios/leaver-snapshot-old.pdf",
                PRIVATE_BUCKET + "/portfolios/leaver-submitted-v1.pdf",
                PRIVATE_BUCKET + "/portfolios/leaver-submitted-v2.pdf",
                PRIVATE_BUCKET + "/portfolios/leaver-hidden.pdf",
                PRIVATE_BUCKET + "/interview-tts/" + seeded.firstSession() + "/1.wav",
                PRIVATE_BUCKET + "/interview-tts/" + seeded.firstSession() + "/2.wav",
                PRIVATE_BUCKET + "/interview-tts/" + seeded.secondSession() + "/1.wav");
        assertThat(visibleApplicants).isNotEmpty().containsOnly(0);
    }

    @Test
    @DisplayName("탈퇴 트랜잭션이 롤백되면 데이터가 그대로 남고 S3 파일을 지우지 않는다")
    void rollbackKeepsRowsAndFiles() {
        // given
        Member member = signup("rollback@weiver.test");
        seed(member, "rollback");
        Map<String, List<String>> before = allRows();
        doThrow(new IllegalStateException("redis down"))
                .when(tokenVersions).increaseVersion(member.publicId(), UserRole.APPLICANT);

        // when
        ResponseEntity<JsonNode> response = withdraw(member);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(allRows()).isEqualTo(before);
        verifyNoInteractions(s3Template);
    }

    @Test
    @DisplayName("해석하지 못하는 파일 주소, 빈 스크립트 항목, S3 삭제 실패가 있어도 탈퇴하고, 나머지 파일을 지우며 로그를 남긴다")
    void fileProblemsDoNotBlockWithdrawal() {
        // given
        Member member = signup("file-problem@weiver.test");
        Seeded seeded = seed(member, "problem");
        jdbc.update("UPDATE applicants SET photo_url = 'broken-photo-address' WHERE applicant_id = ?", member.id());
        jdbc.update("UPDATE interview_sessions SET transcript = transcript || 'null'::jsonb WHERE applicant_id = ?", member.id());
        doThrow(new RuntimeException("S3 unavailable"))
                .when(s3Template).deleteObject(PRIVATE_BUCKET, "portfolios/problem-common.pdf");

        // when
        ResponseEntity<JsonNode> response = withdraw(member);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(countApplicants(member.id())).isZero();
        assertThat(deletedObjects).hasSize(7)
                .contains(PRIVATE_BUCKET + "/portfolios/problem-hidden.pdf",
                        PRIVATE_BUCKET + "/interview-tts/" + seeded.secondSession() + "/1.wav");
        List<String> messages = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(message -> message.contains("수동 정리 필요") && message.contains("broken-photo-address"))
                .anyMatch(message -> message.contains("수동 정리 필요") && message.contains("portfolios/problem-common.pdf"));
        assertThat(messages.stream().filter(message -> message.contains("탈퇴 데이터 삭제 완료")))
                .singleElement().asString()
                .contains("applicants=1", "interview_sessions=2", "files=8")
                .doesNotContain(member.publicId(), "file-problem@weiver.test");
    }

    @Test
    @DisplayName("탈퇴 뒤 옛 토큰은 거부되고, 같은 이메일로 다시 가입해도 옛 토큰은 새 계정에 쓸 수 없다")
    void sameEmailCanSignUpAgainAndOldTokensStayRejected() {
        // given
        Member old = signup("again@weiver.test");
        assertThat(withdraw(old).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(withdraw(old), HttpStatus.UNAUTHORIZED, "INVALID_TOKEN");

        // when
        Member rejoined = signup("again@weiver.test");

        // then
        assertThat(rejoined.publicId()).isNotEqualTo(old.publicId());
        assertError(withdraw(old), HttpStatus.UNAUTHORIZED, "INVALID_TOKEN");
        HttpHeaders oldRefresh = csrfHeaders();
        oldRefresh.add(HttpHeaders.COOKIE, "refreshToken=" + old.refreshToken());
        assertError(http.exchange("/api/auth/reissue", HttpMethod.POST, new HttpEntity<>(oldRefresh), JsonNode.class),
                HttpStatus.UNAUTHORIZED, "REFRESH_TOKEN_NOT_FOUND");
        assertThat(countApplicants(rejoined.id())).isOne();
        assertThat(withdraw(rejoined).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("삭제 서비스는 카카오 연결 행도 지우고, 영속성 컨텍스트에 수정된 하위 엔티티가 남아 있어도 커밋된다")
    void deletionServiceHandlesKakaoLinkAndManagedEntities() {
        // given
        Member member = signup("kakao@weiver.test");
        seed(member, "kakao");
        tx.executeWithoutResult(status -> em.persist(ApplicantKakaoAccount.builder()
                .applicant(em.find(Applicant.class, member.id())).kakaoUserId(20261225L).build()));
        Set<String> tables = tablesReferencingApplicant();
        assertThat(ownedRows(tables, member.id()).get(KAKAO_TABLE)).hasSize(1);

        // when
        tx.executeWithoutResult(status -> {
            Applicant applicant = em.find(Applicant.class, member.id());
            em.createQuery("SELECT p FROM ApplicantJobPosting p WHERE p.applicant = :applicant", ApplicantJobPosting.class)
                    .setParameter("applicant", applicant).getResultList()
                    .forEach(posting -> posting.delete(LocalDateTime.now()));
            applicant.updatePassword("changed");
            deletionService.deleteAll(applicant);
        });

        // then
        ownedRows(tables, member.id()).forEach((table, rows) -> assertThat(rows).as(table).isEmpty());
        assertThat(countApplicants(member.id())).isZero();
    }

    // ===================== 준비 데이터 =====================

    private record Member(Long id, String publicId, String accessToken, String refreshToken) {
    }

    private record Seeded(UUID firstSession, UUID secondSession) {
    }

    /** 가입 때 생기는 지원자·약관 동의를 뺀 나머지 테이블에 행을 넣는다. 파일 이름은 {@code tag}로 구분한다. */
    private Seeded seed(Member member, String tag) {
        return tx.execute(status -> {
            Applicant applicant = em.find(Applicant.class, member.id());
            OffsetDateTime now = OffsetDateTime.now();

            Resume master = persist(Resume.master(applicant));
            persistResumeItems(applicant, master);
            EssayQuestion question = persist(EssayQuestion.builder().sequence(1).maxLength(500).question("문항").build());
            persist(EssayAnswer.builder().applicant(applicant).essayQuestion(question).answer("답변").build());
            persist(Portfolio.builder().applicant(applicant).fileName("common.pdf").fileType("pdf")
                    .fileKey(privateUrl("portfolios/" + tag + "-common.pdf")).build());
            // 첫 제출 뒤 공통 포트폴리오를 바꿔, 옛 파일은 제출 스냅샷에만 남은 상태
            persist(analysisSubmission(applicant, 1, tag + "-snapshot-old", now));
            persist(analysisSubmission(applicant, 2, tag + "-common", now));
            persist(TechnicalSkillReport.builder().applicant(applicant).skillTags(List.of("Java")).build());
            persist(CultureReport.builder().applicant(applicant).build());
            persist(Inquiry.builder().applicant(applicant).title("문의").content("내용").build());
            persistMatching(applicant, tag);

            // 두 번 제출하고 분석을 재시도한 공고. 현재 포트폴리오는 두 번째 제출본과 같은 파일이다.
            ApplicantJobPosting posting = persistPosting(applicant, tag + "-submitted-v2");
            PostingDocumentSubmission first = persist(documentSubmission(posting, 1, tag + "-submitted-v1", now));
            PostingDocumentSubmission second = persist(documentSubmission(posting, 2, tag + "-submitted-v2", now));
            persistRetriedAnalysis(posting, first, second, now);

            // 삭제로 숨긴 공고
            ApplicantJobPosting hidden = persistPosting(applicant, tag + "-hidden");
            persist(new PostingJdAnalysis(hidden, 1, UUID.randomUUID().toString(), now));
            hidden.delete(LocalDateTime.now());

            InterviewSession firstSession = persistInterview(applicant, posting, 2);
            InterviewSession secondSession = persistInterview(applicant, hidden, 1);

            em.flush();
            em.createNativeQuery("UPDATE applicants SET photo_url = :url WHERE applicant_id = :id")
                    .setParameter("url", "https://" + PUBLIC_BUCKET + ".s3.ap-northeast-2.amazonaws.com/profiles/" + tag + ".png")
                    .setParameter("id", member.id()).executeUpdate();
            return new Seeded(firstSession.getInterviewSessionId(), secondSession.getInterviewSessionId());
        });
    }

    private void persistResumeItems(Applicant applicant, Resume resume) {
        persist(Education.builder().applicant(applicant).resume(resume).degree(Degree.BACHELOR).schoolName("학교")
                .major("전공").startDate(YearMonth.of(2020, 3)).status(Status.values()[0]).build());
        persist(WorkExperience.builder().applicant(applicant).resume(resume).companyName("회사").position("사원")
                .startDate(LocalDate.of(2024, 1, 1)).employmentType(EmploymentType.FULL_TIME).build());
        persist(Certificate.builder().applicant(applicant).resume(resume).certificateName("자격증")
                .acquisitionDate(LocalDate.of(2024, 1, 1)).build());
        persist(Award.builder().applicant(applicant).resume(resume).awardName("수상")
                .awardDate(LocalDate.of(2024, 1, 1)).build());
    }

    private ApplicantJobPosting persistPosting(Applicant applicant, String fileName) {
        ApplicantJobPosting posting = persist(ApplicantJobPosting.builder().applicant(applicant)
                .companyName("회사").positionName("백엔드").description("공고").build());
        persistResumeItems(applicant, persist(Resume.application(applicant, posting)));
        persist(ApplicantJobPostingEssay.builder().jobPosting(posting).build());
        persist(ApplicationPortfolio.builder().jobPosting(posting).title("포트폴리오").fileName("file.pdf")
                .fileKey(privateUrl("portfolios/" + fileName + ".pdf")).build());
        return posting;
    }

    private void persistRetriedAnalysis(ApplicantJobPosting posting, PostingDocumentSubmission first,
                                        PostingDocumentSubmission second, OffsetDateTime now) {
        PostingJdAnalysis jd = persist(new PostingJdAnalysis(posting, 1, UUID.randomUUID().toString(), now));
        PostingAnalysisAttempt jdFirst = persist(PostingAnalysisAttempt.first(jd, first));
        jd.fail("AI", "FAILED");
        jdFirst.finishJd(false);
        em.flush();
        PostingAnalysisAttempt jdRetry = persist(PostingAnalysisAttempt.retry(jd, second, UUID.randomUUID().toString(), now));
        jd.succeed(PostingJdAnalysis.JdStatus.OK, null);
        jdRetry.finishJd(true);
        PostingDocumentAnalysis document = persist(
                PostingDocumentAnalysis.request(second, jd, UUID.randomUUID().toString(), now));
        persist(PostingAnalysisAttempt.first(document));
    }

    private InterviewSession persistInterview(Applicant applicant, ApplicantJobPosting posting, int questions) {
        InterviewSession session = InterviewSession.builder().applicant(applicant).jobPosting(posting)
                .quarter("2026Q4").sessionStatus(InterviewSessionStatus.REPORT_COMPLETED).build();
        for (int sequence = 1; sequence <= questions; sequence++) {
            session.appendQuestion("S_0" + sequence + "_00", sequence, "질문");
        }
        persist(session);
        persist(DetailAnalysisReport.builder().applicant(applicant).interviewSession(session).build());
        persist(InterviewErrorReport.builder().interviewSession(session).content("오류").build());
        return session;
    }

    private void persistMatching(Applicant applicant, String tag) {
        Company company = persist(Company.builder().loginId(tag + "-company").password("encoded")
                .companyType(CompanyType.STARTUP).companyName("기업").employeeNum(50).companyCeoName("대표")
                .foundedYear(LocalDate.of(2020, 1, 1)).avgSale(100).address("주소").cultureDescription("문화")
                .directionDescription("방향").workPace(WorkPace.FAST_EXECUTION)
                .decisionMaking(DecisionMaking.TEAM_CONSENSUS).roleDefinition(RoleDefinition.CLEAR_RESPONSIBILITY)
                .operationStyle(OperationStyle.STABILITY_ORIENTED).build());
        JobPosting companyPosting = persist(JobPosting.builder().company(company).title("기업 공고")
                .jobCategory("개발").detailedJob("백엔드").deadline(LocalDate.now().plusDays(10))
                .status(JobPostingStatus.ACTIVE).build());
        MatchResult match = persist(MatchResult.builder().applicant(applicant).jobPosting(companyPosting).build());
        persist(Notification.builder().company(company).type(NotificationType.values()[0]).message("새 매칭")
                .matchId(match.getMatchId()).jdId(companyPosting.getJdId()).build());
    }

    private static ApplicantAnalysisSubmission analysisSubmission(Applicant applicant, int version, String fileName,
                                                                  OffsetDateTime now) {
        return ApplicantAnalysisSubmission.request(applicant, version, UUID.randomUUID().toString(),
                Map.of("portfolio", Map.of("file", fileOf(fileName))), "0".repeat(64), now, Duration.ofMinutes(10));
    }

    private static PostingDocumentSubmission documentSubmission(ApplicantJobPosting posting, int version,
                                                                String fileName, OffsetDateTime now) {
        return PostingDocumentSubmission.submit(posting, version,
                Map.of("portfolio", Map.of("file", fileOf(fileName))), "0".repeat(64),
                "portfolios/" + fileName + ".pdf", now);
    }

    private static Map<String, Object> fileOf(String fileName) {
        return Map.of("bucket", PRIVATE_BUCKET, "key", "portfolios/" + fileName + ".pdf");
    }

    private static String privateUrl(String key) {
        return "https://" + PRIVATE_BUCKET + ".s3.ap-northeast-2.amazonaws.com/" + key;
    }

    private <T> T persist(T entity) {
        em.persist(entity);
        return entity;
    }

    // ===================== DB 확인 =====================

    private record ForeignKey(String child, String childColumns, String parent, String parentColumns) {
    }

    private List<ForeignKey> foreignKeys() {
        return jdbc.query("""
                SELECT c.conrelid::regclass::text AS child, c.confrelid::regclass::text AS parent,
                       (SELECT string_agg(quote_ident(a.attname), ', ' ORDER BY k.position)
                          FROM unnest(c.conkey) WITH ORDINALITY k(number, position)
                          JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.number) AS child_columns,
                       (SELECT string_agg(quote_ident(a.attname), ', ' ORDER BY k.position)
                          FROM unnest(c.confkey) WITH ORDINALITY k(number, position)
                          JOIN pg_attribute a ON a.attrelid = c.confrelid AND a.attnum = k.number) AS parent_columns
                  FROM pg_constraint c
                 WHERE c.contype = 'f' AND c.connamespace = 'public'::regnamespace
                """, (rs, row) -> new ForeignKey(rs.getString("child"), rs.getString("child_columns"),
                rs.getString("parent"), rs.getString("parent_columns")));
    }

    /** applicants와, 외래 키를 따라 applicants에 닿는 모든 테이블. */
    private Set<String> tablesReferencingApplicant() {
        Set<String> tables = new HashSet<>(Set.of("applicants"));
        List<ForeignKey> keys = foreignKeys();
        boolean added = true;
        while (added) {
            added = tables.addAll(keys.stream().filter(key -> tables.contains(key.parent()))
                    .map(ForeignKey::child).collect(Collectors.toSet()));
        }
        assertThat(tables).contains("posting_analysis_attempts", "interview_error_reports", "educations");
        return tables;
    }

    private Map<String, List<String>> ownedRows(Set<String> tables, Long applicantId) {
        List<ForeignKey> keys = foreignKeys();
        Map<String, List<String>> rows = new LinkedHashMap<>();
        for (String table : tables) {
            rows.put(table, jdbc.queryForList("SELECT t::text FROM " + table + " t WHERE "
                    + ownedBy(table, applicantId, tables, keys), String.class));
        }
        return rows;
    }

    private static String ownedBy(String table, Long applicantId, Set<String> tables, List<ForeignKey> keys) {
        if (table.equals("applicants")) {
            return "applicant_id = " + applicantId;
        }
        return keys.stream()
                .filter(key -> key.child().equals(table) && tables.contains(key.parent()))
                .map(key -> "(" + key.childColumns() + ") IN (SELECT " + key.parentColumns() + " FROM " + key.parent()
                        + " WHERE " + ownedBy(key.parent(), applicantId, tables, keys) + ")")
                .collect(Collectors.joining(" OR ", "(", ")"));
    }

    private Map<String, List<String>> allRows() {
        Map<String, List<String>> rows = new LinkedHashMap<>();
        for (String table : jdbc.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename", String.class)) {
            rows.put(table, jdbc.queryForList("SELECT t::text FROM " + table + " t ORDER BY 1", String.class));
        }
        return rows;
    }

    private Integer countApplicants(Long applicantId) {
        return jdbc.queryForObject("SELECT count(*) FROM applicants WHERE applicant_id = ?", Integer.class, applicantId);
    }

    // ===================== HTTP =====================

    private Member signup(String email) {
        String verificationToken = post("/email/verify", Map.of("email", email, "code", "000000"), HttpStatus.OK)
                .getBody().at("/data/verificationToken").asText();
        String signupToken = post("/signup/init", Map.of("email", email, "password", PASSWORD,
                "passwordConfirm", PASSWORD, "verificationToken", verificationToken), HttpStatus.OK)
                .getBody().at("/data/signupToken").asText();
        ResponseEntity<JsonNode> completed = post("/signup/agreements", Map.of("signupToken", signupToken,
                "agreements", Map.of("termsOfService", true, "privacyPolicy", true, "individualMemberTerms", true,
                        "aiAnalysisConsent", true, "sensitiveDataConsent", true, "marketingConsent", false)),
                HttpStatus.CREATED);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT applicant_id, public_id FROM applicants WHERE email = ?", email);
        return new Member((Long) row.get("applicant_id"), (String) row.get("public_id"),
                completed.getBody().at("/data/accessToken").asText(), cookie(completed, "refreshToken"));
    }

    private ResponseEntity<JsonNode> post(String path, Object body, HttpStatus expected) {
        ResponseEntity<JsonNode> response = http.exchange(AUTH + path, HttpMethod.POST,
                new HttpEntity<>(body, csrfHeaders()), JsonNode.class);
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(expected);
        return response;
    }

    private ResponseEntity<JsonNode> withdraw(Member member) {
        HttpHeaders headers = csrfHeaders();
        headers.setBearerAuth(member.accessToken());
        return http.exchange(AUTH + "/me", HttpMethod.DELETE, new HttpEntity<>(headers), JsonNode.class);
    }

    private HttpHeaders csrfHeaders() {
        String token = cookie(http.getForEntity("/api/auth/csrf", JsonNode.class), "XSRF-TOKEN");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add(HttpHeaders.COOKIE, "XSRF-TOKEN=" + token);
        headers.add("X-XSRF-TOKEN", token);
        return headers;
    }

    private static String cookie(ResponseEntity<?> response, String name) {
        return response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals(name))
                .findFirst().orElseThrow().getValue();
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).as(String.valueOf(response.getBody())).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
