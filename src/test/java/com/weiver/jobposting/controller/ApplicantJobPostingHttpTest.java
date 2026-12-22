package com.weiver.jobposting.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.repository.ResumeRepository;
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
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.security.jwt.repository.BlacklistTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.event.PostingJdInput;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.InterviewReadinessService;
import com.weiver.jobposting.service.PostingDocumentAnalysisRequestService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.jobposting.service.PostingAnalysisPublishHelper;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import com.weiver.jobposting.service.PostingEditLockService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.amqp.AmqpException;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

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
    @Import({PostingAnalysisPublishHelper.class, ApplicantJobPostingService.class, PostingJdAnalysisService.class, ApplicantProvider.class, CommittedInputs.class,
            PostingEditLockService.class, PostingAnalysisAttemptService.class,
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

    @Autowired private ApplicantJobPostingService postings;
    @Autowired private ResumeRepository resumes;
    @Autowired private InterviewSessionRepository sessions;
    @Autowired private DetailAnalysisReportRepository reports;
    @Autowired private TransactionTemplate transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CommittedInputs inputs;

    static class CommittedInputs {
        private final List<PostingJdInput> events = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void onCommit(PostingJdInput input) {
            events.add(input);
        }

        List<PostingJdInput> forPosting(String id) {
            return events.stream().filter(input -> input.postingPublicId().equals(id)).toList();
        }
    }

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ApplicantRepository applicants;

    @Autowired
    private JwtTokenProvider tokens;

    @MockitoBean
    private DomainEventPublisher publisher;

    @MockitoBean
    private BlacklistTokenRepository blacklist;

    @MockitoBean
    private TokenVersionRepository tokenVersions;

    /** 같은 패키지의 서류 제출 컨트롤러가 스캔되므로 자리만 채운다. 제출 동작은 PostingDocumentSubmissionHttpTest가 검증한다. */
    @MockitoBean
    private PostingDocumentSubmissionService documentSubmissions;
    @MockitoBean
    private PostingDocumentAnalysisRequestService documentAnalysisRequests;
    /** 같은 패키지의 서류 분석 조회 컨트롤러 자리 채움. 조회 동작은 PostingDocumentAnalysisHttpTest가 검증한다. */
    @MockitoBean
    private InterviewReadinessService interviewReadiness;
    /** 같은 패키지의 분석하기 컨트롤러 자리 채움. 동작은 PostingAnalysisRequestHttpTest가 검증한다. */
    @MockitoBean
    private PostingAnalysisRequestService analysisRequests;


    @Test
    @DisplayName("공고 등록은 JD 분석을 요청하지 않는다(#265: '분석하기'에서만 요청). 발행 0건, 요청 이력 없음")
    void createDoesNotRequestJdAnalysis() {
        Applicant owner = applicants.save(Applicant.builder().email("jd-send@example.test").build());
        HttpHeaders headers = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        doThrow(new AmqpException("전송 실패")).when(publisher).publish(any(), any());

        String id = createdId(post(headers, """
                {"companyName":"회사","positionName":"개발","description":"공고"}
                """));

        verify(publisher, never()).publish(any(), any());
        assertThat(inputs.forPosting(id)).isEmpty();
        assertThat(get(headers, POSTINGS + "/" + id + "/jd-analysis").getBody()
                .at("/data/status").asText()).isEqualTo("NOT_REQUESTED");
    }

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
            assertThat(paths.path("/api/job-postings/{postingPublicId}").has("patch")).isTrue();
            JsonNode fields = response.getBody().at("/components/schemas/ApplicantJobPostingUpdateRequestDTO/properties");
            assertThat(fields.has("description")).isTrue();
            assertThat(fields.has("urlProvided")).isFalse();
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

    @Test
    @DisplayName("공고 수정으로 이력서·면접·리포트 연결을 유지하고 분석 입력이 바뀔 때만 JD 버전을 올린다")
    void updateKeepsHistoryAndChangesOnlyJdInputs() {
        Applicant owner = applicants.save(Applicant.builder().email("patch-owner@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String id = createPosting(auth);
        ApplicantJobPosting posting = postings.requireOwnedPosting(owner.getPublicId(), id);
        Resume resume = resumes.save(Resume.application(owner, posting));
        InterviewSession session = sessions.save(InterviewSession.builder()
                .applicant(owner).jobPosting(posting).quarter("2026Q4").build());
        DetailAnalysisReport report = reports.save(DetailAnalysisReport.builder()
                .applicant(owner).interviewSession(session).build());

        assertThat(posting.getJdVersion()).isOne();
        assertVersion(patch(auth, id, """
                {"companyName":"회사 B","positionName":"데이터","description":"새 본문"}
                """), id, 2);
        assertThat(get(auth, POSTINGS + "/" + id).getBody().at("/data/url").asText()).isEqualTo("https://example.test/a");
        assertVersion(patch(auth, id, """
                {"description":"새 본문"}
                """), id, 2);
        assertVersion(patch(auth, id, """
                {"url":"https://example.test/b"}
                """), id, 2);
        assertThat(get(auth, POSTINGS + "/" + id).getBody().at("/data/url").asText()).isEqualTo("https://example.test/b");
        assertVersion(patch(auth, id, """
                {"url":null}
                """), id, 2);
        assertThat(get(auth, POSTINGS + "/" + id).getBody().at("/data/url").isNull()).isTrue();

        ApplicantJobPosting changed = postings.requireOwnedPosting(owner.getPublicId(), id);
        assertThat(changed.getJobPostingId()).isEqualTo(posting.getJobPostingId());
        assertThat(resumes.findByJobPosting(changed).orElseThrow().getResumeId()).isEqualTo(resume.getResumeId());
        assertThat(sessions.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(changed))
                .extracting(InterviewSession::getInterviewSessionId).containsExactly(session.getInterviewSessionId());
        assertThat(reports.findAllByInterviewSession_JobPosting(changed))
                .extracting(DetailAnalysisReport::getReportId).containsExactly(report.getReportId());
        // #265: 등록·수정은 분석 입력을 전달하지 않는다.
        assertThat(inputs.forPosting(id)).isEmpty();
        verify(publisher, never()).publish(any(), any());
    }

    @Test
    @DisplayName("공고 PATCH는 잘못된 입력·다른 소유자·없는 공고·기업 계정을 거절한다")
    void rejectsInvalidPatch() {
        Applicant owner = applicants.save(Applicant.builder().email("patch-validation@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String id = createPosting(auth);
        for (String invalid : List.of("{}", "{\"companyName\":null}", "{\"description\":\"   \"}",
                "{\"positionName\":\"\"}", "{\"url\":\"bad\"}", "{\"url\":\"\"}",
                "{\"companyName\":\"" + "가".repeat(256) + "\"}", "{\"description\":null,\"url\":null}")) {
            assertError(patch(auth, id, invalid), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        }
        String body = "{\"description\":\"변경\"}";
        var other = applicants.save(Applicant.builder().email("patch-other@example.test").build());
        HttpHeaders anonymous = new HttpHeaders();
        anonymous.putAll(auth);
        anonymous.remove(HttpHeaders.AUTHORIZATION);
        assertError(patch(anonymous, id, body), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(patch(authHeaders(other.getPublicId(), UserRole.APPLICANT), id, body),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(patch(auth, UUID.randomUUID().toString(), body), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(patch(authHeaders(UUID.randomUUID().toString(), UserRole.COMPANY), id, body),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(patch(auth, id, "{\"description\":123}"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(inputs.forPosting(id)).isEmpty();
        assertThat(postings.requireOwnedPosting(owner.getPublicId(), id).getJdVersion()).isOne();
    }

    @Test
    @DisplayName("공고 수정이 롤백되면 버전과 내용이 보존되고 커밋 후 분석 입력도 전달되지 않는다")
    void rollbackDiscardsUpdate() {
        Applicant owner = applicants.save(Applicant.builder().email("patch-rollback@example.test").build());
        String id = createPosting(authHeaders(owner.getPublicId(), UserRole.APPLICANT));
        var request = new ApplicantJobPostingUpdateRequestDTO(null, "데이터", null, null, false);
        transactions.executeWithoutResult(status -> {
            assertThat(postings.update(owner.getPublicId(), id, request).jdVersion()).isEqualTo(2);
            status.flush();
            status.setRollbackOnly();
        });
        ApplicantJobPosting result = postings.requireOwnedPosting(owner.getPublicId(), id);
        assertThat(result.getJdVersion()).isOne();
        assertThat(result.getPositionName()).isEqualTo("백엔드");
        assertThat(inputs.forPosting(id)).isEmpty();
    }

    @Test
    @DisplayName("회사명·본문·노트 동시 수정에서 세 값이 보존되고 JD 버전은 두 번만 증가한다")
    void concurrentUpdatesKeepFieldsAndNote() throws Exception {
        Applicant owner = applicants.save(Applicant.builder().email("patch-race@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String id = createPosting(auth);
        CyclicBarrier start = new CyclicBarrier(3);
        try (var executor = Executors.newFixedThreadPool(3)) {
            var name = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return patch(auth, id, "{\"companyName\":\"회사 C\"}");
            });
            var text = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return patch(auth, id, "{\"description\":\"변경\"}");
            });
            var note = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return http.exchange(POSTINGS + "/" + id + "/note", HttpMethod.PUT,
                        new HttpEntity<>("{\"note\":\"메모\"}", auth), JsonNode.class);
            });
            assertThat(note.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(List.of(name.get(15, TimeUnit.SECONDS), text.get(15, TimeUnit.SECONDS)))
                    .extracting(response -> response.getBody().at("/data/jdVersion").asInt())
                    .containsExactlyInAnyOrder(2, 3);
        }
        ApplicantJobPosting result = postings.requireOwnedPosting(owner.getPublicId(), id);
        assertThat(result.getCompanyName()).isEqualTo("회사 C");
        assertThat(result.getDescription()).isEqualTo("변경");
        assertThat(result.getNote()).isEqualTo("메모");
        assertThat(result.getJdVersion()).isEqualTo(3);
        assertThat(inputs.forPosting(id)).isEmpty();
    }

    @Test
    @DisplayName("PostgreSQL이 저장하지 못하는 NUL 문자는 수정 전에 거절한다")
    void rejectsNullCharacter() {
        Applicant owner = applicants.save(Applicant.builder().email("patch-nul@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String id = createPosting(auth);
        for (String field : List.of("companyName", "positionName", "description", "url")) {
            String body = "{\"" + field + "\":\"https://example.test/a\\u0000b\"}";
            assertError(patch(auth, id, body), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        }
        assertThat(postings.requireOwnedPosting(owner.getPublicId(), id).getJdVersion()).isOne();
        assertThat(inputs.forPosting(id)).isEmpty();
    }

    @Test
    @DisplayName("공고 수정 잠금은 같은 지원자의 다른 공고 수정을 막지 않는다")
    void otherPostingDoesNotWait() {
        Applicant owner = applicants.save(Applicant.builder().email("patch-independent@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String first = createPosting(auth);
        String second = createPosting(auth);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            transactions.executeWithoutResult(status -> {
                postings.requireOwnedPostingForUpdate(owner.getPublicId(), first);
                var update = executor.submit(() -> patch(auth, second, "{\"description\":\"변경\"}"));
                await().atMost(Duration.ofSeconds(5)).until(update::isDone);
                assertVersion(update.resultNow(), second, 2);
            });
        }
    }

    @Test
    @DisplayName("같은 공고는 첫 수정의 커밋을 기다리고 변경된 내용과 버전을 이어받는다")
    void waitsForCommittedPosting() throws Exception {
        Applicant owner = applicants.save(Applicant.builder().email("patch-wait@example.test").build());
        HttpHeaders auth = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String id = createPosting(auth);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = transactions.execute(status -> {
                postings.update(owner.getPublicId(), id,
                        new ApplicantJobPostingUpdateRequestDTO("회사 B", null, null, null, false));
                Integer blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                var update = executor.submit(() -> patch(auth, id, "{\"description\":\"변경\"}"));
                await().atMost(Duration.ofSeconds(8)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        select exists (
                            select 1 from pg_stat_activity
                            where wait_event_type = 'Lock'
                              and ? = any(pg_blocking_pids(pid))
                              and query like '%from applicant_job_postings%'
                              and query like '%for %update%'
                        )
                        """, Boolean.class, blocker)));
                assertThat(update.isDone()).isFalse();
                return update;
            });
            assertVersion(pending.get(15, TimeUnit.SECONDS), id, 3);
        }
        ApplicantJobPosting result = postings.requireOwnedPosting(owner.getPublicId(), id);
        assertThat(result.getCompanyName()).isEqualTo("회사 B");
        assertThat(result.getDescription()).isEqualTo("변경");
    }

    private String createPosting(HttpHeaders auth) {
        return createdId(post(auth, """
                {"companyName":"회사 A","positionName":"백엔드","description":"본문","url":"https://example.test/a"}
                """));
    }

    private ResponseEntity<JsonNode> patch(HttpHeaders auth, String id, String body) {
        return http.exchange(POSTINGS + "/" + id, HttpMethod.PATCH, new HttpEntity<>(body, auth), JsonNode.class);
    }

    private void assertVersion(ResponseEntity<JsonNode> response, String id, int expected) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/data/postingPublicId").asText()).isEqualTo(id);
        assertThat(response.getBody().at("/data/jdVersion").asInt()).isEqualTo(expected);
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
