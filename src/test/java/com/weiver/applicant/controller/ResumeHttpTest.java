package com.weiver.applicant.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeService;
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
import com.weiver.jobposting.controller.ApplicantJobPostingController;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 HTTP(TestRestTemplate)·보안 필터·PostgreSQL과 실제 #230 공고 등록 API로 이력서 흐름 전체를 확인한다(V7).
 */
@SpringBootTest(classes = ResumeHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/resume-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "jwt.secret=resume-http-test-signing-key-resume-http-test",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class ResumeHttpTest {

    private static final String POSTINGS = "/api/job-postings";
    private static final String MASTER = "/api/resumes/master";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @Import({MasterResumeController.class, ApplicationResumeController.class, ResumeService.class,
            ResumeItemService.class, ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class,
            ApplicantProvider.class, GlobalExceptionHandler.class, CookieProvider.class,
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
    @Autowired private JwtTokenProvider tokens;

    @MockitoBean private BlacklistTokenRepository blacklist;
    @MockitoBean private TokenVersionRepository tokenVersions;

    @Test
    @DisplayName("V7: 공고 A·B 등록 → 마스터 항목 추가 → A는 MASTER 복사, B는 EMPTY → 재생성 409 → 항목 POST/PATCH/DELETE → 타인 404 → 마스터·A·B 독립")
    void resumeFlowOverRealHttp() {
        // given: 실제 #230 API로 공고 A·B 등록
        Applicant owner = applicants.save(Applicant.builder().email("resume-owner@example.test").build());
        Applicant other = applicants.save(Applicant.builder().email("resume-other@example.test").build());
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        HttpHeaders otherHeaders = authHeaders(other.getPublicId(), UserRole.APPLICANT);
        String postingA = createPosting(ownerHeaders, "회사 A");
        String postingB = createPosting(ownerHeaders, "회사 B");
        String resumeA = POSTINGS + "/" + postingA + "/resume";
        String resumeB = POSTINGS + "/" + postingB + "/resume";

        // 마스터가 없을 때 조회는 빈 응답이고 행을 만들지 않는다
        ResponseEntity<JsonNode> emptyMaster = exchange(ownerHeaders, HttpMethod.GET, MASTER, null);
        assertThat(emptyMaster.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptyMaster.getBody().at("/data/educations")).isEmpty();
        assertError(exchange(ownerHeaders, HttpMethod.GET, resumeA, null), HttpStatus.NOT_FOUND, "RESUME_NOT_FOUND");

        // when: 마스터 항목 네 종류 추가(마스터 지연 생성)
        long masterEducation = createdId(exchange(ownerHeaders, HttpMethod.POST, MASTER + "/educations", """
                {"degreeType":"BACHELOR","schoolName":"한양대","major":"컴퓨터공학","gpa":4.1,"gpaScale":4.5,
                 "startDate":"2019-03","endDate":"2023-02","status":"GRADUATED"}
                """), "educationId");
        long masterExperience = createdId(exchange(ownerHeaders, HttpMethod.POST, MASTER + "/experiences", """
                {"companyName":"원래 회사","position":"사원","employmentType":"PART_TIME","employmentStatus":"RESIGNED",
                 "startDate":"2023-01","endDate":"2023-12","duties":"백엔드 개발"}
                """), "experienceId");
        createdId(exchange(ownerHeaders, HttpMethod.POST, MASTER + "/certificates", """
                {"certificateName":"TOEIC","acquisitionDate":"2024-01-01","scoreOrGrade":"900"}
                """), "certificateId");
        createdId(exchange(ownerHeaders, HttpMethod.POST, MASTER + "/awards", """
                {"awardName":"최우수상","issuer":"학교","awardDate":"2022-11-01","description":"해커톤 1위"}
                """), "awardId");

        // A는 MASTER 복사, B는 EMPTY
        ResponseEntity<JsonNode> createdA = exchange(ownerHeaders, HttpMethod.POST, resumeA, "{\"source\":\"MASTER\"}");
        ResponseEntity<JsonNode> createdB = exchange(ownerHeaders, HttpMethod.POST, resumeB, "{\"source\":\"EMPTY\"}");

        // then
        assertThat(createdA.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode a = createdA.getBody().path("data");
        assertThat(a.path("resumeType").asText()).isEqualTo("APPLICATION");
        assertThat(a.path("postingPublicId").asText()).isEqualTo(postingA);
        assertThat(a.at("/educations/0/schoolName").asText()).isEqualTo("한양대");
        assertThat(a.at("/educations/0/gpaScale").asDouble()).isEqualTo(4.5);
        assertThat(a.at("/workExperiences/0/employmentStatus").asText()).isEqualTo("RESIGNED");
        assertThat(a.at("/workExperiences/0/startDate").asText()).isEqualTo("2023-01");
        assertThat(a.at("/workExperiences/0/endDate").asText()).isEqualTo("2023-12");
        assertThat(a.at("/certificates/0/scoreOrGrade").asText()).isEqualTo("900");
        assertThat(a.at("/awards/0/description").asText()).isEqualTo("해커톤 1위");
        long copiedEducation = a.at("/educations/0/educationId").asLong();
        long copiedAward = a.at("/awards/0/awardId").asLong();
        assertThat(copiedEducation).isNotEqualTo(masterEducation);
        assertThat(createdB.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(createdB.getBody().at("/data/educations")).isEmpty();

        // 재생성은 409
        assertError(exchange(ownerHeaders, HttpMethod.POST, resumeA, "{\"source\":\"EMPTY\"}"),
                HttpStatus.CONFLICT, "RESUME_ALREADY_EXISTS");
        assertError(exchange(ownerHeaders, HttpMethod.POST, resumeB, "{\"source\":\"bogus\"}"),
                HttpStatus.BAD_REQUEST, "MALFORMED_JSON");

        // 공고별 항목 POST/PATCH/DELETE
        long bCertificate = createdId(exchange(ownerHeaders, HttpMethod.POST, resumeB + "/certificates", """
                {"certificateName":"SQLD","acquisitionDate":"2024-03-01"}
                """), "certificateId");
        ResponseEntity<JsonNode> patched = exchange(ownerHeaders, HttpMethod.PATCH,
                resumeA + "/educations/" + copiedEducation, """
                {"degreeType":"MASTER","schoolName":"A용 대학원","major":"전산","startDate":"2023-03","status":"ACTIVE"}
                """);
        assertThat(patched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(patched.getBody().at("/data/schoolName").asText()).isEqualTo("A용 대학원");
        assertThat(patched.getBody().at("/data/gpa").isNull()).isTrue();
        ResponseEntity<JsonNode> deleted = exchange(ownerHeaders, HttpMethod.DELETE, resumeA + "/awards/" + copiedAward, null);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deleted.getBody().path("data").isNull()).isTrue();
        assertError(exchange(ownerHeaders, HttpMethod.PATCH, resumeA + "/educations/" + copiedEducation, """
                {"degreeType":"MASTER","schoolName":"x","major":"x","gpa":4.0,"startDate":"2023-03","status":"ACTIVE"}
                """), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        // 마스터 항목 ID로 A 항목을 고치면 404(다른 이력서 소속)
        assertError(exchange(ownerHeaders, HttpMethod.DELETE, resumeA + "/educations/" + masterEducation, null),
                HttpStatus.NOT_FOUND, "EDUCATION_NOT_FOUND");
        // 마스터 경로로 A 항목 ID를 지우면 404
        assertError(exchange(ownerHeaders, HttpMethod.DELETE, MASTER + "/educations/" + copiedEducation, null),
                HttpStatus.NOT_FOUND, "EDUCATION_NOT_FOUND");

        // 타인 접근은 404
        assertError(exchange(otherHeaders, HttpMethod.GET, resumeA, null), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(exchange(otherHeaders, HttpMethod.POST, resumeA, "{\"source\":\"EMPTY\"}"),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(exchange(otherHeaders, HttpMethod.DELETE, MASTER + "/experiences/" + masterExperience, null),
                HttpStatus.NOT_FOUND, "EXPERIENCE_NOT_FOUND");
        assertError(exchange(otherHeaders, HttpMethod.DELETE, resumeB + "/certificates/" + bCertificate, null),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");

        // 마스터 수정이 A에 영향 없음
        assertThat(exchange(ownerHeaders, HttpMethod.PATCH, MASTER + "/experiences/" + masterExperience, """
                {"companyName":"마스터만 바꾼 회사","position":"대리","employmentType":"FULL_TIME",
                 "employmentStatus":"EMPLOYED","startDate":"2024-01","duties":"리드"}
                """).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 마스터·A·B 독립
        JsonNode master = exchange(ownerHeaders, HttpMethod.GET, MASTER, null).getBody().path("data");
        JsonNode aAfter = exchange(ownerHeaders, HttpMethod.GET, resumeA, null).getBody().path("data");
        JsonNode bAfter = exchange(ownerHeaders, HttpMethod.GET, resumeB, null).getBody().path("data");
        assertThat(master.at("/educations/0/schoolName").asText()).isEqualTo("한양대");
        assertThat(master.path("awards")).hasSize(1);
        assertThat(master.at("/workExperiences/0/companyName").asText()).isEqualTo("마스터만 바꾼 회사");
        assertThat(master.path("certificates")).hasSize(1);
        assertThat(aAfter.at("/educations/0/schoolName").asText()).isEqualTo("A용 대학원");
        assertThat(aAfter.path("awards")).isEmpty();
        assertThat(aAfter.at("/workExperiences/0/companyName").asText()).isEqualTo("원래 회사");
        assertThat(bAfter.path("educations")).isEmpty();
        assertThat(bAfter.at("/certificates/0/certificateName").asText()).isEqualTo("SQLD");
        assertThat(bAfter.at("/certificates/0/issuer").isNull()).isTrue();
        // 타인의 마스터는 여전히 비어 있다
        assertThat(exchange(otherHeaders, HttpMethod.GET, MASTER, null).getBody().at("/data/educations")).isEmpty();
    }

    @Test
    @DisplayName("V7: 비인증은 401, 기업 계정은 403이다")
    void rejectsUnauthenticatedAndCompany() {
        HttpHeaders companyHeaders = authHeaders(java.util.UUID.randomUUID().toString(), UserRole.COMPANY);
        assertError(exchange(new HttpHeaders(), HttpMethod.GET, MASTER, null), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(exchange(companyHeaders, HttpMethod.GET, MASTER, null), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    private String createPosting(HttpHeaders headers, String companyName) {
        ResponseEntity<JsonNode> response = exchange(headers, HttpMethod.POST, POSTINGS,
                "{\"companyName\":\"" + companyName + "\",\"positionName\":\"백엔드\",\"description\":\"공고 내용\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private long createdId(ResponseEntity<JsonNode> response, String idField) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = response.getBody().path("data").path(idField).asLong();
        assertThat(id).isPositive();
        return id;
    }

    private HttpHeaders authHeaders(String publicId, UserRole role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, role, 0));
        HttpCookie csrf = exchange(headers, HttpMethod.GET, POSTINGS, null).getHeaders()
                .getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> exchange(HttpHeaders headers, HttpMethod method, String path, String body) {
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
