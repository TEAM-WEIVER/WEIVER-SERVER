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
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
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
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.type.PostingDocumentSubmitStatus;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
    @Import({PostingAnalysisPublishHelper.class, ApplicantJobPostingService.class, PostingEditLockService.class, PostingAnalysisAttemptService.class, ApplicantProvider.class, ResumeService.class,
            ApplicantJobPostingEssayService.class, ApplicationPortfolioService.class,
            PostingDocumentSnapshotService.class, PostingDocumentSubmissionService.class,
            PostingDocumentAnalysisRequestService.class, PostingJdAnalysisService.class, PostingAnalysisRequestService.class,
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
    @Autowired
    private PostingAnalysisRequestService analysisRequests;

    @MockitoBean
    private S3Service s3;
    @MockitoBean
    private DomainEventPublisher publisher;

    @Test
    @DisplayName("커넥션 하나에서도 JD 미전달 확정 후 잠금이 해제되고 같은 공고로 재시도한다")
    void retriesAfterConfirmedFailure() {
        String owner = applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build())
                .getPublicId();
        String posting = postings.create(owner,
                new ApplicantJobPostingRequestDTO("회사", "백엔드", "공고 내용", null)).postingPublicId();
        resumes.createApplicationResume(owner, posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        essays.saveFinal(owner, posting, new ApplicantJobPostingEssayRequestDTO(
                List.of(new ApplicantJobPostingEssayRequestDTO.Item("지원 동기", "답변"))));
        org.mockito.Mockito.doAnswer(call -> {
            com.weiver.global.event.dto.EventEnvelope<?> event = call.getArgument(0);
            java.util.function.Consumer<DomainEventPublisher.PublishFailure> callback = call.getArgument(1);
            try {
                callback.accept(new DomainEventPublisher.PublishFailure(event.eventId(), "BROKER_SEND_FAILED", "test"));
            } catch (RuntimeException ex) {
                throw new AssertionError(ex);
            }
            throw new IllegalStateException("broker down");
        }).doNothing().when(publisher).publish(any(), any());
        analysisRequests.request(owner, posting);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("""
                        select status from posting_jd_analyses a join applicant_job_postings p
                        on p.job_posting_id = a.job_posting_id where p.public_id = ?
                        """, String.class, posting)).isEqualTo("FAILED"));
        assertThat(analysisRequests.request(owner, posting).requestedStage()).isEqualTo(PostingAnalysisAttempt.Stage.JD);
        verify(publisher, times(2)).publish(any(), any());
    }

    @Test
    @DisplayName("커넥션 풀이 1개여도 제출과 '분석하기'의 서류 분석 요청은 커넥션을 더 빌리지 않는다")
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

        // JD 분석 성공은 #248 완료 경로 대신 행으로 준비해 '분석하기'의 서류 요청까지 한 커넥션에서 돌게 한다.
        jdbc.update("""
                insert into posting_jd_analyses
                    (job_posting_id, jd_version, event_id, status, jd_status, requested_at, finished_at)
                select job_posting_id, jd_version, ?, 'SUCCEEDED', 'INSUFFICIENT', now(), now()
                from applicant_job_postings where public_id = ?
                """, UUID.randomUUID().toString(), posting);

        var response = submissions.submit(owner, posting);

        assertThat(response.submissionVersion()).isEqualTo(1);
        // #265: 제출은 분석을 요청하지 않는다.
        assertThat(response.analysisStatus()).isEqualTo(PostingDocumentSubmitStatus.NOT_REQUESTED);
        verify(publisher, never()).publish(any(), any());

        assertThat(analysisRequests.request(owner, posting).requestedStage())
                .isEqualTo(PostingAnalysisAttempt.Stage.DOCUMENT);
        verify(publisher).publish(any(), any());
    }

    @Test
    @DisplayName("커밋 뒤 발행 결과가 불명확하면 '분석하기'는 성공하고 요청 행은 REQUESTED로 남는다(재발행은 하지 않는다)")
    void keepsRequestWhenPublishFails() {
        when(s3.resolveObjectLocation(anyString())).thenAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));
        willThrow(new IllegalStateException("broker down")).given(publisher).publish(any(), any());
        String owner = applicants.save(Applicant.builder().email(UUID.randomUUID() + "@example.test").build())
                .getPublicId();
        String posting = postings.create(owner,
                new ApplicantJobPostingRequestDTO("회사", "백엔드", "공고 내용", null)).postingPublicId();
        resumes.createApplicationResume(owner, posting, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        essays.saveFinal(owner, posting, new ApplicantJobPostingEssayRequestDTO(
                List.of(new ApplicantJobPostingEssayRequestDTO.Item("지원 동기", "답변"))));
        jdbc.update("""
                insert into application_portfolios
                    (public_id, job_posting_id, title, file_name, file_size, file_key, create_time)
                select ?, job_posting_id, '포트폴리오', 'a.pdf', 10, 'portfolios/a.pdf', now()
                from applicant_job_postings where public_id = ?
                """, UUID.randomUUID().toString(), posting);
        jdbc.update("""
                insert into posting_jd_analyses
                    (job_posting_id, jd_version, event_id, status, jd_status, requested_at, finished_at)
                select job_posting_id, jd_version, ?, 'SUCCEEDED', 'OK', now(), now()
                from applicant_job_postings where public_id = ?
                """, UUID.randomUUID().toString(), posting);

        assertThat(submissions.submit(owner, posting).analysisStatus()).isEqualTo(PostingDocumentSubmitStatus.NOT_REQUESTED);
        verify(publisher, never()).publish(any(), any());
        assertThat(analysisRequests.request(owner, posting).requestedStage())
                .isEqualTo(PostingAnalysisAttempt.Stage.DOCUMENT);
        // 요청 행이 REQUESTED로 남아 진행 중이므로 다시 눌러도 재발행하지 않고 거절한다.
        assertThatThrownBy(() -> analysisRequests.request(owner, posting))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode()).isEqualTo(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);

        verify(publisher, times(1)).publish(any(), any());
        assertThat(jdbc.queryForObject("""
                select status from posting_document_analyses a
                join applicant_job_postings p on p.job_posting_id = a.job_posting_id where p.public_id = ?
                """, String.class, posting)).isEqualTo("REQUESTED");
    }
}
