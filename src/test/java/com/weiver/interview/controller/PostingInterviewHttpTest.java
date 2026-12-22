package com.weiver.interview.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.common.UserRole;
import com.weiver.global.config.CorsConfig;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.config.SecurityConfig;
import com.weiver.global.config.SwaggerConfig;
import com.weiver.global.exception.handler.GlobalExceptionHandler;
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
import com.weiver.interview.service.InterviewAnswerVoiceService;
import com.weiver.interview.service.InterviewFlowService;
import com.weiver.interview.service.InterviewHistoryService;
import com.weiver.interview.service.InterviewReportService;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.controller.ApplicantJobPostingController;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V6: 실제 HTTP(TestRestTemplate)·보안 필터·PostgreSQL과 실제 #230 공고 등록 API로 두 GET을 확인한다.
 *
 * <p>저장소에 STOMP 통합 테스트 형식이 없어 면접 시작은 여기서 STOMP로 하지 않는다. 시작은 V5 서비스 통합 테스트
 * (PostingInterviewFlowIntegrationTest)가 맡고, 여기서는 세션·리포트 행을 리포지토리로 넣는다.
 * InterviewController의 다른 협력 서비스(면접 진행·음성)는 이 검증과 무관해 대역으로 둔다.
 */
@SpringBootTest(classes = PostingInterviewHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/posting-interview-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "jwt.secret=posting-interview-http-test-signing-key-0123",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class PostingInterviewHttpTest {

    private static final String POSTINGS = "/api/job-postings";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @Import({PostingInterviewController.class, InterviewController.class, InterviewHistoryService.class,
            ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class, ApplicantProvider.class,
            GlobalExceptionHandler.class, CookieProvider.class,
            JpaAuditingConfig.class, QueryDslConfig.class, SecurityConfig.class, CorsConfig.class,
            SwaggerConfig.class, CsrfCookieFilter.class, JwtAuthenticationFilter.class, JwtTokenProvider.class,
            BearerTokenResolver.class, SecurityErrorResponseWriter.class})
    static class HttpTestConfig {

        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return new PostgreSQLContainer<>("postgres:15-alpine");
        }
    }

    @Autowired private TestRestTemplate http;
    @Autowired private ApplicantRepository applicants;
    @Autowired private ApplicantJobPostingRepository postings;
    @Autowired private InterviewSessionRepository sessions;
    @Autowired private DetailAnalysisReportRepository reports;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtTokenProvider tokens;

    @MockitoBean private BlacklistTokenRepository blacklist;
    @MockitoBean private TokenVersionRepository tokenVersions;
    @MockitoBean private InterviewFlowService interviewFlowService;
    @MockitoBean private InterviewAnswerVoiceService interviewAnswerVoiceService;
    @MockitoBean private InterviewReportService interviewReportService;

    @Test
    @DisplayName("V6: 공고 A·B 목록 격리와 정렬, 세션 상세의 리포트·공고 ID, 타인 404를 실제 HTTP로 확인한다")
    void postingInterviewsOverRealHttp() {
        // given: 실제 #230 API로 공고 A·B 등록, 세션과 리포트 행 준비
        Applicant owner = applicants.save(Applicant.builder().email("http-interview-owner@example.test").build());
        Applicant other = applicants.save(Applicant.builder().email("http-interview-other@example.test").build());
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        HttpHeaders otherHeaders = authHeaders(other.getPublicId(), UserRole.APPLICANT);
        String postingA = createPosting(ownerHeaders, "회사 A");
        String postingB = createPosting(ownerHeaders, "회사 B");
        ApplicantJobPosting entityA = postings.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
                postingA, owner.getPublicId()).orElseThrow();
        ApplicantJobPosting entityB = postings.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
                postingB, owner.getPublicId()).orElseThrow();
        InterviewSession aOld = session(owner, entityA, InterviewSessionStatus.REPORT_COMPLETED, LocalDateTime.of(2026, 12, 1, 9, 0));
        InterviewSession aNew = session(owner, entityA, InterviewSessionStatus.QUESTION_READY, LocalDateTime.of(2026, 12, 2, 9, 0));
        InterviewSession b = session(owner, entityB, InterviewSessionStatus.FINISHED, LocalDateTime.of(2026, 12, 3, 9, 0));
        InterviewSession legacy = session(owner, null, InterviewSessionStatus.REPORT_COMPLETED, LocalDateTime.of(2026, 6, 1, 9, 0));
        reports.save(DetailAnalysisReport.builder().applicant(owner).interviewSession(aOld)
                .skillAnalysis(Map.of("criteria_summary", Map.of("logic", Map.of("score", 4))))
                .cultureAnalysis(Map.of("culture_axis", Map.of("x_axis", 0.1, "y_axis", 0.2)))
                .build());

        // when & then: 공고별 목록(최근 시작순, 공고 없는 세션 제외)
        JsonNode listA = ok(exchange(ownerHeaders, POSTINGS + "/" + postingA + "/interviews"));
        assertThat(listA).hasSize(2);
        assertThat(listA.get(0).path("interview_session_id").asText()).isEqualTo(aNew.getInterviewSessionId().toString());
        assertThat(listA.get(0).path("status").asText()).isEqualTo("QUESTION_READY");
        assertThat(listA.get(0).path("started_at").asText()).isEqualTo("2026-12-02T09:00:00");
        assertThat(listA.get(1).path("interview_session_id").asText()).isEqualTo(aOld.getInterviewSessionId().toString());
        // 총점: 리포트 없는 세션은 null, 리포트 있는 세션은 기준 점수 평균(4) × 20
        assertThat(listA.get(0).path("overall_score").isNull()).isTrue();
        assertThat(listA.get(1).path("overall_score").asInt()).isEqualTo(80);
        JsonNode listB = ok(exchange(ownerHeaders, POSTINGS + "/" + postingB + "/interviews"));
        assertThat(listB).hasSize(1);
        assertThat(listB.get(0).path("interview_session_id").asText()).isEqualTo(b.getInterviewSessionId().toString());
        assertThat(listA.toString() + listB).doesNotContain(legacy.getInterviewSessionId().toString());

        // 세션 상세: 리포트 있는 세션 / 리포트 없는 세션 / 공고 없는 기존 세션
        JsonNode detailOld = ok(exchange(ownerHeaders, "/api/interviews/" + aOld.getInterviewSessionId()));
        assertThat(detailOld.path("posting_public_id").asText()).isEqualTo(postingA);
        assertThat(detailOld.path("status").asText()).isEqualTo("REPORT_COMPLETED");
        assertThat(detailOld.at("/report/skill_analysis/criteria_summary/logic/score").asInt()).isEqualTo(4);
        assertThat(detailOld.at("/report/culture_analysis/culture_axis/y_axis").asDouble()).isEqualTo(0.2);
        assertThat(detailOld.has("transcript")).isFalse();
        JsonNode detailB = ok(exchange(ownerHeaders, "/api/interviews/" + b.getInterviewSessionId()));
        assertThat(detailB.path("posting_public_id").asText()).isEqualTo(postingB);
        assertThat(detailB.path("report").isNull()).isTrue();
        JsonNode detailLegacy = ok(exchange(ownerHeaders, "/api/interviews/" + legacy.getInterviewSessionId()));
        assertThat(detailLegacy.path("posting_public_id").isNull()).isTrue();
        assertThat(detailLegacy.path("report").isNull()).isTrue();

        // 타인·미존재는 404
        assertError(exchange(otherHeaders, POSTINGS + "/" + postingA + "/interviews"), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(exchange(otherHeaders, "/api/interviews/" + aOld.getInterviewSessionId()),
                HttpStatus.NOT_FOUND, "INTERVIEW_SESSION_NOT_FOUND");
        assertError(exchange(ownerHeaders, POSTINGS + "/" + UUID.randomUUID() + "/interviews"),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(exchange(ownerHeaders, "/api/interviews/" + UUID.randomUUID()),
                HttpStatus.NOT_FOUND, "INTERVIEW_SESSION_NOT_FOUND");
    }

    @Test
    @DisplayName("V6: 두 GET 모두 비인증은 401 UNAUTHORIZED, 기업 계정은 403 FORBIDDEN이다")
    void rejectsUnauthenticatedAndCompany() {
        HttpHeaders companyHeaders = authHeaders(UUID.randomUUID().toString(), UserRole.COMPANY);
        String listPath = POSTINGS + "/" + UUID.randomUUID() + "/interviews";
        String detailPath = "/api/interviews/" + UUID.randomUUID();

        assertError(exchange(new HttpHeaders(), listPath), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(exchange(new HttpHeaders(), detailPath), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(exchange(companyHeaders, listPath), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(exchange(companyHeaders, detailPath), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    @DisplayName("#241: 삭제한 잔여 횟수 API(GET /api/interviews/remaining)는 더 이상 응답 데이터를 주지 않고 세션 상세 경로의 UUID 변환 실패(400 BIND_FAILED)가 된다")
    void remainingEndpointIsRemoved() {
        // given
        Applicant owner = applicants.save(Applicant.builder().email("http-remaining-owner@example.test").build());
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);

        // when
        ResponseEntity<JsonNode> response = exchange(ownerHeaders, "/api/interviews/remaining");

        // then
        assertError(response, HttpStatus.BAD_REQUEST, "BIND_FAILED");
        assertThat(response.getBody().has("data")).isFalse();
    }

    private InterviewSession session(Applicant applicant, ApplicantJobPosting posting,
                                     InterviewSessionStatus status, LocalDateTime createTime) {
        InterviewSession saved = sessions.save(InterviewSession.builder()
                .applicant(applicant).jobPosting(posting).quarter("2026Q4").sessionStatus(status).build());
        jdbcTemplate.update("UPDATE interview_sessions SET create_time = ? WHERE interview_id = ?",
                createTime, saved.getInterviewId());
        return saved;
    }

    private String createPosting(HttpHeaders headers, String companyName) {
        ResponseEntity<JsonNode> response = http.exchange(POSTINGS, HttpMethod.POST, new HttpEntity<>(
                "{\"companyName\":\"" + companyName + "\",\"positionName\":\"백엔드\",\"description\":\"공고 내용\"}",
                headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private HttpHeaders authHeaders(String publicId, UserRole role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, role, 0));
        HttpCookie csrf = exchange(headers, POSTINGS).getHeaders()
                .getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> exchange(HttpHeaders headers, String path) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(null, headers), JsonNode.class);
    }

    private JsonNode ok(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("status").asText()).isEqualTo("success");
        return response.getBody().path("data");
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
