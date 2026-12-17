package com.weiver.portfolio;

import com.fasterxml.jackson.databind.JsonNode;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.common.UserRole;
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
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.controller.ApplicantJobPostingController;
import com.weiver.portfolio.controller.ApplicationPortfolioController;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.HttpCookie;
import java.util.UUID;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ApplicationPortfolioHttpTest.HttpTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=optional:classpath:/application-portfolio-http-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "jwt.secret=application-portfolio-http-test-signing-key",
                "jwt.access-token-expiration=60000",
                "cookie.csrf-token.cookie-name=XSRF-TOKEN",
                "cookie.csrf-token.header-name=X-XSRF-TOKEN",
                "cookie.csrf-token.path=/",
                "cookie.csrf-token.same-site=Lax"
        })
class ApplicationPortfolioHttpTest {

    private static final String POSTINGS = "/api/job-postings";

    @DynamicPropertySource
    static void copyMultipartLimits(DynamicPropertyRegistry registry) {
        var config = new YamlPropertiesFactoryBean();
        config.setResources(new ClassPathResource("application.yaml"));
        var limits = config.getObject();
        registry.add("spring.servlet.multipart.max-file-size",
                () -> limits.getProperty("spring.servlet.multipart.max-file-size"));
        registry.add("spring.servlet.multipart.max-request-size",
                () -> limits.getProperty("spring.servlet.multipart.max-request-size"));
        registry.add("server.tomcat.max-swallow-size",
                () -> limits.getProperty("server.tomcat.max-swallow-size"));
    }

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @Import({ApplicantJobPostingController.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class, ApplicantProvider.class,
            ApplicationPortfolioController.class, ApplicationPortfolioService.class, GlobalExceptionHandler.class, CookieProvider.class,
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

    @MockitoBean
    private S3Service s3;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ApplicationPortfolioService portfolios;

    private final Map<String, String> files = new ConcurrentHashMap<>();

    @BeforeEach
    void configureStorageDouble() {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        when(s3.privateUpload(any(), anyString(), eq(MediaType.APPLICATION_PDF_VALUE))).thenAnswer(invocation -> {
            MultipartFile file = invocation.getArgument(0);
            if ("upload-fail.pdf".equals(file.getOriginalFilename())) {
                throw new IllegalStateException("업로드 실패 주입");
            }
            return upload(file);
        });
        when(s3.getPresignedUrl(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            assertThat(files).containsKey(key);
            return "https://example.test/download/" + key;
        });
        when(s3.resolveObjectLocation(anyString())).thenAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        doAnswer(invocation -> {
            files.remove(invocation.getArgument(0));
            return null;
        }).when(s3).deleteFileQuietly(anyString());
    }

    @Test
    @DisplayName("공고별 등록·제목 수정·교체·삭제와 본인 다운로드 권한을 확인한다")
    void separatesPostingsAndOwners() {
        String owner = applicant();
        HttpHeaders auth = auth(owner);
        HttpHeaders other = auth(applicant());
        String a = createPosting(auth);
        String b = createPosting(auth);
        assertError(get(other, a), HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(write(other, HttpMethod.POST, a, "다른 사용자", "other.pdf", pdf(50)),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(write(auth, HttpMethod.POST, a, " ", "invalid.pdf", pdf(50)),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertError(write(auth, HttpMethod.POST, a, "제목", null, null),
                HttpStatus.BAD_REQUEST, "BAD_REQUEST");
        assertThat(write(auth, HttpMethod.POST, a, "A", "a.pdf", pdf(50)).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(write(auth, HttpMethod.POST, b, "B", "b.pdf", pdf(60)).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode before = get(auth, a).getBody().path("data");
        assertError(write(other, HttpMethod.PATCH, a, "타인", null, null),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertError(http.exchange(path(a), HttpMethod.DELETE, new HttpEntity<>(other), JsonNode.class),
                HttpStatus.NOT_FOUND, "JOB_POSTING_NOT_FOUND");
        assertThat(write(auth, HttpMethod.PATCH, a, "새 제목", null, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode renamed = get(auth, a).getBody().path("data");
        assertThat(renamed.path("title").asText()).isEqualTo("새 제목");
        assertThat(renamed.path("downloadUrl")).isEqualTo(before.path("downloadUrl"));
        assertThat(write(auth, HttpMethod.PATCH, a, null, "new.pdf", pdf(55)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(portfolios.findFile(owner, a).orElseThrow().fileName()).isEqualTo("new.pdf");
        assertThat(portfolios.findFile(owner, b).orElseThrow().fileName()).isEqualTo("b.pdf");
        assertThat(http.exchange(path(a), HttpMethod.DELETE, new HttpEntity<>(auth), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(get(auth, a), HttpStatus.NOT_FOUND, "PORTFOLIO_NOT_FOUND");
        assertThat(portfolios.findFile(owner, a)).isEmpty();
        assertThat(get(auth, b).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(files.values()).containsExactly("b.pdf");
    }

    @Test
    @DisplayName("PDF 10MiB는 허용하고 초과·확장자 위조·다른 확장자는 거부한다")
    void validatesMultipartBoundaries() {
        HttpHeaders auth = auth(applicant());
        String posting = createPosting(auth);
        assertError(write(auth, HttpMethod.POST, posting, "제목", "too-big.pdf", pdf(10 * 1024 * 1024 + 1)),
                HttpStatus.PAYLOAD_TOO_LARGE, "PORTFOLIO_FILE_TOO_LARGE");
        assertError(write(auth, HttpMethod.POST, posting, "제목", "fake.pdf", new byte[10]),
                HttpStatus.BAD_REQUEST, "PORTFOLIO_INVALID_FILE_TYPE");
        assertError(write(auth, HttpMethod.POST, posting, "제목", "wrong.txt", pdf(50)),
                HttpStatus.BAD_REQUEST, "PORTFOLIO_INVALID_FILE_TYPE");
        assertThat(write(auth, HttpMethod.POST, posting, "제목", "limit.pdf", pdf(10 * 1024 * 1024)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        JsonNode file = get(auth, posting).getBody().path("data");
        assertThat(file.path("fileSize").asLong()).isEqualTo(10 * 1024 * 1024);
        assertThat(file.path("fileType").asText()).isEqualTo("application/pdf");
    }

    @Test
    @DisplayName("배포와 같은 Tomcat 설정에서 multipart 전체 요청 한도 초과를 413으로 거부한다")
    void rejectsOversizedMultipartRequest() {
        HttpHeaders auth = auth(applicant());
        String posting = createPosting(auth);
        assertError(write(auth, HttpMethod.POST, posting, "제목", "large.pdf", pdf(11 * 1024 * 1024)),
                HttpStatus.PAYLOAD_TOO_LARGE, "PORTFOLIO_FILE_TOO_LARGE");
    }

    @Test
    @DisplayName("S3 업로드 실패와 실제 PostgreSQL 반영 실패에서 기존 파일을 보존한다")
    void preservesPreviousFileOnWriteFailures() {
        HttpHeaders auth = auth(applicant());
        String posting = createPosting(auth);
        assertThat(write(auth, HttpMethod.POST, posting, "기존 제목", "original.pdf", pdf(50)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        JsonNode before = get(auth, posting).getBody().path("data");
        assertError(write(auth, HttpMethod.PATCH, posting, "새 제목", "upload-fail.pdf", pdf(51)),
                HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_SERVER_ERROR");
        assertThat(get(auth, posting).getBody().path("data")).isEqualTo(before);
        jdbc.execute("""
                alter table application_portfolios add constraint test_reject_replacement
                check (file_name <> 'db-fail.pdf')
                """);
        assertError(write(auth, HttpMethod.PATCH, posting, "새 제목", "db-fail.pdf", pdf(52)),
                HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_SERVER_ERROR");
        assertThat(get(auth, posting).getBody().path("data")).isEqualTo(before);
        assertThat(files.values()).containsExactly("original.pdf");
    }

    @Test
    @DisplayName("같은 공고의 두 업로드가 모두 진행돼도 등록 하나만 성공한다")
    void allowsOnlyOneConcurrentRegistration() throws Exception {
        HttpHeaders auth = auth(applicant());
        String posting = createPosting(auth);
        CyclicBarrier bothUploaded = new CyclicBarrier(2);
        when(s3.privateUpload(any(), anyString(), eq(MediaType.APPLICATION_PDF_VALUE))).thenAnswer(invocation -> {
            String key = upload(invocation.getArgument(0));
            bothUploaded.await(10, TimeUnit.SECONDS);
            return key;
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> write(auth, HttpMethod.POST, posting, "A", "one.pdf", pdf(50)));
            var second = executor.submit(() -> write(auth, HttpMethod.POST, posting, "B", "two.pdf", pdf(60)));
            var results = java.util.List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertThat(results).extracting(ResponseEntity::getStatusCode)
                    .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
            assertError(results.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT).findFirst().orElseThrow(),
                    HttpStatus.CONFLICT, "PORTFOLIO_ALREADY_EXISTS");
        }
        assertThat(files).hasSize(1);
        assertThat(get(auth, posting).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private String upload(MultipartFile file) {
        String key = UUID.randomUUID().toString();
        files.put(key, file.getOriginalFilename());
        return key;
    }

    private byte[] pdf(int size) {
        byte[] data = new byte[size];
        byte[] header = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, data, 0, header.length);
        return data;
    }

    private String applicant() {
        return applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build()).getPublicId();
    }

    private HttpHeaders auth(String publicId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(publicId, UserRole.APPLICANT, 0));
        ResponseEntity<JsonNode> response = http.exchange(POSTINGS, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        HttpCookie csrf = response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .flatMap(value -> HttpCookie.parse(value).stream())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow();
        headers.add(HttpHeaders.COOKIE, csrf.getName() + "=" + csrf.getValue());
        headers.add("X-XSRF-TOKEN", csrf.getValue());
        return headers;
    }

    private String createPosting(HttpHeaders auth) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(auth);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var response = http.exchange(POSTINGS, HttpMethod.POST, new HttpEntity<>("""
                {"companyName":"회사","positionName":"백엔드","description":"공고 내용"}
                """, headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().at("/data/postingPublicId").asText();
    }

    private String path(String posting) {
        return POSTINGS + "/" + posting + "/portfolio";
    }

    private ResponseEntity<JsonNode> get(HttpHeaders auth, String posting) {
        return http.exchange(path(posting), HttpMethod.GET, new HttpEntity<>(auth), JsonNode.class);
    }

    private ResponseEntity<JsonNode> write(HttpHeaders auth, HttpMethod method, String posting,
                                           String title, String fileName, byte[] data) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(auth);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        var parts = new LinkedMultiValueMap<String, Object>();
        if (title != null) {
            HttpHeaders json = new HttpHeaders();
            json.setContentType(MediaType.APPLICATION_JSON);
            parts.add("requestDTO", new HttpEntity<>(Map.of("title", title), json));
        }
        if (data != null) {
            parts.add("portfolio", new ByteArrayResource(data) {
                @Override
                public String getFilename() {
                    return fileName;
                }
            });
        }
        return http.exchange(path(posting), method, new HttpEntity<>(parts, headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String error) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(error);
    }
}
