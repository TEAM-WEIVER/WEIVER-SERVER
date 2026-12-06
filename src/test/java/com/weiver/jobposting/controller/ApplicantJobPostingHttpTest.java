package com.weiver.jobposting.controller;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ApplicantJobPostingHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/applicant-job-posting-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "jwt.secret=applicant-job-posting-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class ApplicantJobPostingHttpTest {

    private static final String POSTINGS = "/api/job-postings";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @ComponentScan(basePackages = {"com.weiver.company.controller", "com.weiver.dashboard.controller",
            "com.weiver.jobposting.controller", "com.weiver.matching.controller"},
            useDefaultFilters = false, includeFilters = @ComponentScan.Filter(RestController.class))
    @ComponentScan(basePackages = "com.weiver.auth.controller", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "com[.]weiver[.]auth[.]controller[.]CompanyAuthController"))
    @Import({ApplicantJobPostingService.class, ApplicantProvider.class,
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

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ApplicantRepository applicants;

    @Autowired
    private JwtTokenProvider tokens;

    @MockitoBean
    private BlacklistTokenRepository blacklist;

    @MockitoBean
    private TokenVersionRepository tokenVersions;


    @Test
    @DisplayName("실제 HTTP와 PostgreSQL에서 URL 없는 등록, 공고별 상세 및 소유자 격리를 확인한다")
    void applicantPostingFlow() {
        // given
        Applicant owner = applicants.save(Applicant.builder().email("posting-owner@example.test").build());
        Applicant other = applicants.save(Applicant.builder().email("posting-other@example.test").build());
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        HttpHeaders otherHeaders = authHeaders(other.getPublicId(), UserRole.APPLICANT);

        // when
        ResponseEntity<JsonNode> first = post(ownerHeaders, """
                {"companyName":"회사 A","positionName":"백엔드","description":"A 공고 내용"}
                """);
        ResponseEntity<JsonNode> second = post(ownerHeaders, """
                {"companyName":"회사 B","positionName":"플랫폼","description":"B 공고 내용","url":"https://example.test/b"}
                """);

        // then
        String firstId = createdId(first);
        String secondId = createdId(second);
        assertThat(firstId).isNotEqualTo(secondId);

        ResponseEntity<JsonNode> list = get(ownerHeaders, POSTINGS);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(list.getBody().path("data")).extracting(item -> item.path("postingPublicId").asText())
                .containsExactly(secondId, firstId);

        ResponseEntity<JsonNode> firstDetail = get(ownerHeaders, POSTINGS + "/" + firstId);
        assertThat(firstDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode firstData = firstDetail.getBody().path("data");
        assertThat(firstData.path("postingPublicId").asText()).isEqualTo(firstId);
        assertThat(firstData.path("companyName").asText()).isEqualTo("회사 A");
        assertThat(firstData.path("positionName").asText()).isEqualTo("백엔드");
        assertThat(firstData.path("description").asText()).isEqualTo("A 공고 내용");
        assertThat(firstData.path("url").isNull()).isTrue();

        ResponseEntity<JsonNode> secondDetail = get(ownerHeaders, POSTINGS + "/" + secondId);
        assertThat(secondDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(secondDetail.getBody().at("/data/description").asText()).isEqualTo("B 공고 내용");
        assertThat(secondDetail.getBody().at("/data/url").asText()).isEqualTo("https://example.test/b");

        ResponseEntity<JsonNode> otherList = get(otherHeaders, POSTINGS);
        assertThat(otherList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(otherList.getBody().path("data")).isEmpty();
        assertError(get(otherHeaders, POSTINGS + "/" + firstId), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(get(ownerHeaders, POSTINGS + "/" + UUID.randomUUID()), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
    }

    @Test
    @DisplayName("실제 HTTP에서 필수값 누락, 비인증 사용자 및 기업 계정의 구직자 API 접근을 차단한다")
    void rejectsInvalidOrUnauthorizedRequests() {
        // given
        Applicant owner = applicants.save(Applicant.builder().email("posting-validation@example.test").build());
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        HttpHeaders companyHeaders = authHeaders(UUID.randomUUID().toString(), UserRole.COMPANY);

        // when & then
        assertError(post(ownerHeaders, """
                {"positionName":"백엔드","description":"공고 내용"}
                """), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(post(ownerHeaders, """
                {"companyName":"회사","description":"공고 내용"}
                """), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(post(ownerHeaders, """
                {"companyName":"회사","positionName":"백엔드"}
                """), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(get(new HttpHeaders(), POSTINGS), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(get(companyHeaders, POSTINGS + "/invalid-id"), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(get(companyHeaders, POSTINGS), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(post(companyHeaders, """
                {"companyName":"회사","positionName":"백엔드","description":"공고 내용"}
                """), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    @DisplayName("OpenAPI 문서에 구직자 공고를 제공하고 기업 공고 그룹을 종료한다")
    void documentsOnlyApplicantPostingPaths() {
        for (String path : new String[]{"/v3/api-docs", "/v3/api-docs/weiver"}) {
            ResponseEntity<JsonNode> response = get(new HttpHeaders(), path);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode paths = response.getBody().path("paths");
            assertThat(paths.path("/api/job-postings/{postingPublicId}").has("get")).isTrue();
            assertThat(paths.has("/api/job-postings/{jdId}")).isFalse();
        }

        var swagger = get(new HttpHeaders(), "/v3/api-docs/swagger-config");
        assertThat(swagger.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(swagger.getBody().path("urls")).extracting(entry -> entry.path("name").asText())
                .containsExactly("weiver");
    }

    @Test
    @DisplayName("유효한 구직자 토큰·CSRF로도 종료된 기업 HTTP 경로에 접근할 수 없다")
    void retiredCompanyRoutesAreAbsent() {
        var owner = applicants.save(Applicant.builder().email("retired-company-route-check@example.test").build());
        var headers = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        for (String path : List.of("/api/companies/me", "/api/dashboards/company", "/api/dashboards/job-postings",
                "/api/dashboards/notifications", "/api/job-postings/42", "/api/job-postings/42/applicants",
                "/api/job-postings/42/applicants/some-user/reports/card-summary")) {
            assertError(get(headers, path), HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        for (String path : List.of("/api/auth/companies/login", "/api/companies/job-postings",
                "/api/job-postings/42/applicants/some-user/mail")) {
            assertError(http.exchange(path, HttpMethod.POST, new HttpEntity<>("{}", headers), JsonNode.class),
                    HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
    }

    private HttpHeaders authHeaders(String publicId, UserRole role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, role, 0));
        HttpCookie csrf = get(headers, POSTINGS).getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> post(HttpHeaders headers, String body) {
        return http.exchange(POSTINGS, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(HttpHeaders headers, String path) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private String createdId(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String id = response.getBody().at("/data/postingPublicId").asText();
        assertThat(UUID.fromString(id).toString()).isEqualTo(id);
        assertThat(response.getHeaders().getLocation()).hasToString(POSTINGS + "/" + id);
        return id;
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
