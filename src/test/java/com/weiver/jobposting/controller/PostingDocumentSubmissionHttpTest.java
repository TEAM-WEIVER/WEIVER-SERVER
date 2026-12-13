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
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.PostingDocumentSnapshotService;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import com.weiver.portfolio.controller.ApplicationPortfolioController;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import org.junit.jupiter.api.BeforeEach;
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

import java.net.HttpCookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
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
 * 실제 HTTP와 PostgreSQL 15 컨테이너로 공고별 서류 최종 제출을 검증한다. S3만 메모리 대역으로 바꾼다.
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
    @Import({ApplicantJobPostingController.class, ApplicantJobPostingService.class, ApplicantProvider.class,
            PostingDocumentSubmissionController.class, PostingDocumentSubmissionService.class,
            PostingDocumentSnapshotService.class,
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
    }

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
    @DisplayName("세 서류를 제출본 1로 고정하고 버전·요청 ID·서명 URL 없이 서류만 저장한다")
    void submitsCompleteDocuments() {
        Owner owner = owner();
        String posting = completePosting(owner, "a.pdf");

        JsonNode data = accepted(submit(owner.auth(), posting));

        assertThat(data.path("postingPublicId").asText()).isEqualTo(posting);
        assertThat(data.path("submissionVersion").asInt()).isEqualTo(1);
        assertThat(data.path("changed").asBoolean()).isTrue();
        assertThat(data.path("analysisStatus").asText()).isEqualTo("WAITING_JD");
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
    @DisplayName("빠진 서류를 한 번에 409로 알리고 임시저장만 있는 자기소개서는 최종본으로 보지 않는다")
    void rejectsIncompleteDocuments() {
        Owner owner = owner();
        String posting = createPosting(owner.auth(), "회사 A");

        assertIncomplete(submit(owner.auth(), posting), "RESUME,ESSAY_FINAL,PORTFOLIO");
        createResume(owner.auth(), posting);
        put(owner.auth(), posting + "/essay/draft", "{\"items\":[{\"question\":\"Q\",\"answer\":\"초안\"}]}");
        assertIncomplete(submit(owner.auth(), posting), "ESSAY_FINAL,PORTFOLIO");
        saveFinalEssay(owner.auth(), posting, "최종 답변");
        assertIncomplete(submit(owner.auth(), posting), "PORTFOLIO");

        assertThat(submissionsOf(posting)).isEmpty();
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
    @DisplayName("교차 분석 행은 같은 공고의 제출본에만 복합 FK로 연결되고 조합·요청 ID가 유일하다")
    void enforcesAnalysisConstraints() {
        Owner owner = owner();
        String a = completePosting(owner, "a.pdf");
        accepted(submit(owner.auth(), a));
        PostingDocumentSubmission submission = onlySubmission(a);
        String eventId = UUID.randomUUID().toString();
        PostingDocumentAnalysis saved = analyses.saveAndFlush(
                PostingDocumentAnalysis.request(submission, 1, eventId, OffsetDateTime.now()));

        assertThat(analyses.findByEventId(eventId)).get()
                .extracting(PostingDocumentAnalysis::getDocumentAnalysisId).isEqualTo(saved.getDocumentAnalysisId());
        assertThat(accepted(submit(owner.auth(), a)).path("analysisStatus").asText()).isEqualTo("REQUESTED");
        assertThatThrownBy(() -> analyses.saveAndFlush(
                PostingDocumentAnalysis.request(submission, 1, UUID.randomUUID().toString(), OffsetDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class);

        String b = createPosting(owner.auth(), "회사 B");
        Long postingB = jdbc.queryForObject(
                "select job_posting_id from applicant_job_postings where public_id = ?", Long.class, b);
        assertThatThrownBy(() -> jdbc.update("""
                insert into posting_document_analyses
                    (job_posting_id, jd_version, submission_version, event_id, status, requested_at, create_time)
                values (?, 1, 1, ?, 'REQUESTED', now(), now())
                """, postingB, UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_posting_document_analyses_submission");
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
                 "startDate":"2023-01-01","duties":"결제 API 개발"}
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
