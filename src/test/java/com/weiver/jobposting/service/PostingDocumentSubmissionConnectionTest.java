package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.config.JpaAuditingConfig;
import com.weiver.global.config.QueryDslConfig;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 커넥션 풀이 1개인 실제 PostgreSQL에서 제출한다. 제출 트랜잭션이 공고 행 잠금과 커넥션을 쥔 채 다른 커넥션을 빌리면
 * 시간 초과로 실패한다. 동시 제출이 풀을 모두 차지했을 때 서로 기다리다 멈추는 상황을 한 요청으로 재현한다.
 */
@SpringBootTest(classes = PostingDocumentSubmissionConnectionTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.config.location=optional:classpath:/posting-document-submission-connection-test.yaml",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.flyway.enabled=false",
                "spring.cloud.aws.s3.enabled=false",
                "spring.cloud.aws.sqs.enabled=false",
                "spring.data.redis.repositories.enabled=false",
                "spring.datasource.hikari.maximum-pool-size=1",
                "spring.datasource.hikari.connection-timeout=2000"
        })
class PostingDocumentSubmissionConnectionTest {

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.weiver")
    @EnableJpaRepositories("com.weiver")
    @Import({ApplicantJobPostingService.class, ApplicantProvider.class, ResumeService.class,
            ApplicantJobPostingEssayService.class, ApplicationPortfolioService.class,
            PostingDocumentSnapshotService.class, PostingDocumentSubmissionService.class,
            JpaAuditingConfig.class, QueryDslConfig.class})
    static class TestConfig {

        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return new PostgreSQLContainer<>("postgres:15-alpine");
        }
    }

    @Autowired
    private DataSource dataSource;
    @Autowired
    private ApplicantRepository applicants;
    @Autowired
    private ApplicantJobPostingService postings;
    @Autowired
    private ResumeService resumes;
    @Autowired
    private ApplicantJobPostingEssayService essays;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PostingDocumentSubmissionService submissions;

    @MockitoBean
    private S3Service s3;

    @Test
    @DisplayName("커넥션 풀이 1개여도 제출은 커넥션을 더 빌리지 않고 제출본 1을 만든다")
    void submitsWithinOneConnection() {
        assertThat(((HikariDataSource) dataSource).getMaximumPoolSize()).isEqualTo(1);
        when(s3.resolveObjectLocation(anyString())).thenAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        String owner = applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build())
                .getPublicId();
        String posting = postings.create(owner,
                new ApplicantJobPostingRequestDTO("회사", "백엔드", "공고 내용", null)).postingPublicId();
        resumes.createApplicationResume(owner, posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        essays.saveFinal(owner, posting, new ApplicantJobPostingEssayRequestDTO(
                List.of(new ApplicantJobPostingEssayRequestDTO.Item("지원 동기", "답변"))));
        // 기존 포트폴리오 등록 경로는 풀 1개에서 커넥션을 더 빌리므로(이번 범위 밖) 행을 직접 넣는다.
        jdbc.update("""
                insert into application_portfolios
                    (public_id, job_posting_id, title, file_name, file_size, file_key, create_time)
                select ?, job_posting_id, '포트폴리오', 'a.pdf', 10, 'portfolios/a.pdf', now()
                from applicant_job_postings where public_id = ?
                """, UUID.randomUUID().toString(), posting);

        assertThat(submissions.submit(owner, posting).submissionVersion()).isEqualTo(1);
    }
}
