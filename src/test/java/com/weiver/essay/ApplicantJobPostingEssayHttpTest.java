package com.weiver.essay;

import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.essay.controller.ApplicantJobPostingEssayController;
import com.weiver.essay.domain.ApplicationEssayItem;
import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.domain.EssayAnswer;
import com.weiver.essay.domain.EssayQuestion;
import com.weiver.essay.repository.EssayAnswerRepository;
import com.weiver.essay.repository.EssayQuestionRepository;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.config.CorsConfig;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.config.SecurityConfig;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = ApplicantJobPostingEssayHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/applicant-job-posting-essay-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "jwt.secret=applicant-job-posting-essay-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class ApplicantJobPostingEssayHttpTest {

    private static final String POSTINGS = "/api/job-postings";

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @Import({ApplicantJobPostingEssayController.class, ApplicantJobPostingEssayService.class,
            ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class, ApplicantProvider.class,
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

    @MockitoBean
    private BlacklistTokenRepository blacklist;

    @MockitoBean
    private TokenVersionRepository tokenVersions;

    @Autowired
    private ApplicantJobPostingEssayService essays;
    @Autowired
    private EssayQuestionRepository questions;
    @Autowired
    private EssayAnswerRepository legacyAnswers;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("임시저장 내용을 복원하고 문항 삭제 후 남은 순서로 최종 저장한다")
    void restoresDraftAndFinalizesRemainingItemsInOrder() {
        // given
        Applicant owner = applicant();
        HttpHeaders headers = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String postingId = createPosting(headers, "회사 A");
        String essayPath = essayPath(postingId);
        assertThat(data(get(headers, essayPath)).path("status").asText()).isEqualTo("EMPTY");
        assertThat(data(get(headers, essayPath)).path("items")).isEmpty();

        // when
        JsonNode draft = data(put(headers, essayPath + "/draft", """
                {"items":[{"question":"첫째"},{"question":"삭제할 문항","answer":"삭제할 답변"},
                  {"answer":"마지막"},{}]}
                """));

        // then
        assertThat(draft.path("status").asText()).isEqualTo("DRAFT");
        assertThat(draft.path("hasFinal").asBoolean()).isFalse();
        JsonNode restored = data(get(headers, essayPath));
        assertThat(restored).isEqualTo(draft);
        assertThat(restored.at("/items/0/answer").isNull()).isTrue();
        assertThat(restored.at("/items/2/question").isNull()).isTrue();
        assertThat(restored.at("/items/3/answer").isNull()).isTrue();
        assertThat(essays.findFinalItems(owner.getPublicId(), postingId)).isEmpty();

        assertError(put(headers, essayPath, """
                {"items":[{"question":"첫째","answer":" "}]}"""), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(put(headers, essayPath, """
                {"items":[{"answer":"문항 없음"}]}"""), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(put(headers, essayPath, """
                {"items":[]}"""), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(data(get(headers, essayPath))).isEqualTo(draft);

        JsonNode saved = data(put(headers, essayPath, """
                {"items":[{"question":"첫째","answer":"첫 답변"},{"question":"셋째","answer":"마지막"}]}
                """));
        assertThat(saved.path("status").asText()).isEqualTo("FINAL");
        assertThat(saved.path("hasFinal").asBoolean()).isTrue();
        assertThat(data(get(headers, essayPath))).isEqualTo(saved);
        assertThat(saved.path("items")).extracting(item -> item.path("question").asText())
                .containsExactly("첫째", "셋째");

        JsonNode newDraft = data(put(headers, essayPath + "/draft", """
                {"items":[]}"""));
        assertThat(newDraft.path("status").asText()).isEqualTo("DRAFT");
        assertThat(newDraft.path("hasFinal").asBoolean()).isTrue();
        assertThat(data(get(headers, essayPath))).isEqualTo(newDraft);
        assertThat(essays.findFinalItems(owner.getPublicId(), postingId)).hasValueSatisfying(items ->
                assertThat(items).containsExactly(
                        new ApplicationEssayItem("첫째", "첫 답변"),
                        new ApplicationEssayItem("셋째", "마지막")));
    }

    @Test
    @DisplayName("최종 저장은 한 답변 1,500자를 허용하고 1,501자를 거부한다")
    void validatesFinalAnswerLengthWithoutLosingDraft() {
        // given
        HttpHeaders headers = authHeaders(applicant().getPublicId(), UserRole.APPLICANT);
        String essayPath = essayPath(createPosting(headers, "회사 A"));
        String item = "{\"items\":[{\"question\":\"지원 동기\",\"answer\":\"%s\"}]}";
        String accepted = "가".repeat(1499) + "🙂";
        String rejected = accepted + "나";

        // when & then
        assertThat(data(put(headers, essayPath, item.formatted(accepted))).at("/items/0/answer").asText())
                .isEqualTo(accepted);
        JsonNode draft = data(put(headers, essayPath + "/draft", item.formatted(rejected)));
        assertError(put(headers, essayPath, item.formatted(rejected)), HttpStatus.BAD_REQUEST, "ESSAY_ANSWER_TOO_LONG");
        assertThat(data(get(headers, essayPath))).isEqualTo(draft);
        assertThat(draft.at("/items/0/answer").asText()).isEqualTo(rejected);
    }

    @Test
    @DisplayName("유효하지 않은 유니코드를 거부하고 유니코드 공백은 초안으로만 허용한다")
    void validatesUnicodeWithoutDiscardingDraft() {
        // given
        HttpHeaders headers = authHeaders(applicant().getPublicId(), UserRole.APPLICANT);
        String path = essayPath(createPosting(headers, "회사 A"));
        String malformedQuestion = """
                {"items":[{"question":"\\uD800","answer":"답변"}]}""";
        String malformedAnswer = """
                {"items":[{"question":"문항","answer":"\\uDC00"}]}""";
        String whitespaceQuestion = """
                {"items":[{"question":"\\u00A0\\u202F","answer":"답변"}]}""";
        String whitespaceAnswer = """
                {"items":[{"question":"문항","answer":"\\u00A0"}]}""";

        // when & then
        assertError(put(headers, path + "/draft", malformedQuestion), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(put(headers, path, malformedAnswer), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        JsonNode draft = data(put(headers, path + "/draft", whitespaceAnswer));
        assertError(put(headers, path, whitespaceQuestion), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(put(headers, path, whitespaceAnswer), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(data(get(headers, path))).isEqualTo(draft);
    }

    @Test
    @DisplayName("같은 구직자의 A·B 공고를 분리하고 타인 접근과 공용 문항 변경을 막는다")
    void isolatesPostingsAndLeavesSharedQuestionIntact() {
        // given
        Applicant owner = applicant();
        Applicant other = applicant();
        HttpHeaders ownerHeaders = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        HttpHeaders otherHeaders = authHeaders(other.getPublicId(), UserRole.APPLICANT);
        EssayQuestion shared = questions.save(EssayQuestion.builder()
                .question("공용 질문").sequence(1).maxLength(500).build());
        EssayAnswer legacy = legacyAnswers.save(EssayAnswer.builder()
                .applicant(owner).essayQuestion(shared).answer("기존 답변").build());
        String a = createPosting(ownerHeaders, "회사 A");
        String b = createPosting(ownerHeaders, "회사 B");
        String aPath = essayPath(a);
        String bPath = essayPath(b);

        // when
        String savedA = """
                {"items":[{"question":"공용 질문","answer":"A 답변"}]}""";
        String savedB = """
                {"items":[{"question":"B 질문","answer":"B 답변"}]}""";
        data(put(ownerHeaders, aPath, savedA));
        data(put(ownerHeaders, bPath, savedB));
        data(put(ownerHeaders, aPath + "/draft", """
                {"items":[{"question":"A에서 문항 수정"}]}"""));

        // then
        assertThat(data(get(ownerHeaders, aPath)).at("/items/0/question").asText()).isEqualTo("A에서 문항 수정");
        assertThat(data(get(ownerHeaders, bPath)).at("/items/0/answer").asText()).isEqualTo("B 답변");
        assertError(get(otherHeaders, aPath), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(put(otherHeaders, aPath, savedB), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(put(otherHeaders, aPath + "/draft", savedB), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(get(ownerHeaders, essayPath(UUID.randomUUID().toString())), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(get(new HttpHeaders(), aPath), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(get(authHeaders(other.getPublicId(), UserRole.COMPANY), aPath), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertThatThrownBy(() -> essays.findFinalItems(other.getPublicId(), a))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND));
        assertThat(essays.findFinalItems(owner.getPublicId(), a)).hasValueSatisfying(items ->
                assertThat(items).containsExactly(new ApplicationEssayItem("공용 질문", "A 답변")));
        assertThat(essays.findFinalItems(owner.getPublicId(), b)).hasValueSatisfying(items ->
                assertThat(items).containsExactly(new ApplicationEssayItem("B 질문", "B 답변")));
        assertThat(questions.findById(shared.getQuestionId()).orElseThrow().getQuestion()).isEqualTo("공용 질문");
        assertThat(legacyAnswers.findById(legacy.getAnswerId()).orElseThrow().getAnswer()).isEqualTo("기존 답변");
    }

    @Test
    @DisplayName("한 공고의 최초 임시저장과 최종 저장이 겹쳐도 최종본이 유실되지 않는다")
    void serializesConcurrentFirstWrites() throws Exception {
        // given
        Applicant owner = applicant();
        HttpHeaders headers = authHeaders(owner.getPublicId(), UserRole.APPLICANT);
        String postingId = createPosting(headers, "회사 A");
        String path = essayPath(postingId);
        ApplicantJobPostingEssayRequestDTO draft = new ApplicantJobPostingEssayRequestDTO(
                List.of(new ApplicantJobPostingEssayRequestDTO.Item("편집 중", null)));

        // when & then
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ResponseEntity<JsonNode>> finalized = new TransactionTemplate(transactionManager).execute(status -> {
                essays.saveDraft(owner.getPublicId(), postingId, draft);
                Integer blockerPid = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                var request = executor.submit(() -> put(headers, path, """
                        {"items":[{"question":"최종 질문","answer":"최종 답변"}]}"""));
                await().atMost(Duration.ofSeconds(8)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        select exists (
                            select 1 from pg_stat_activity
                            where wait_event_type = 'Lock'
                              and ? = any(pg_blocking_pids(pid))
                              and query like '%from applicant_job_postings%'
                              and query like '%for %update%'
                        )
                        """, Boolean.class, blockerPid)));
                assertThat(request.isDone()).isFalse();
                return request;
            });
            assertThat(finalized.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(essays.findFinalItems(owner.getPublicId(), postingId)).hasValueSatisfying(items ->
                assertThat(items).containsExactly(new ApplicationEssayItem("최종 질문", "최종 답변")));
    }

    private Applicant applicant() {
        return applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build());
    }

    private String createPosting(HttpHeaders headers, String company) {
        ResponseEntity<JsonNode> response = http.exchange(POSTINGS, HttpMethod.POST, new HttpEntity<>("""
                {"companyName":"%s","positionName":"백엔드","description":"공고 내용"}
                """.formatted(company), headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private String essayPath(String postingId) {
        return POSTINGS + "/" + postingId + "/essay";
    }

    private JsonNode data(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().path("data");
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

    private ResponseEntity<JsonNode> put(HttpHeaders headers, String path, String body) {
        return http.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(HttpHeaders headers, String path) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String errorCode) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
    }
}
