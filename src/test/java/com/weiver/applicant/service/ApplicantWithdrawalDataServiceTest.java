package com.weiver.applicant.service;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAgreement;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.repository.ApplicantWithdrawalRepository;
import com.weiver.essay.domain.EssayAnswer;
import com.weiver.essay.domain.EssayQuestion;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.s3.domain.S3WithdrawalDeletion;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.repository.S3WithdrawalDeletionRepository;
import com.weiver.global.s3.service.S3WithdrawalDeletionWorker;
import com.weiver.global.s3.service.S3WithdrawalEraser;
import com.weiver.global.speech.config.SpeechProperties;
import com.weiver.inquiry.domain.Inquiry;
import com.weiver.interview.domain.InterviewErrorReport;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.portfolio.domain.Portfolio;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Utilities;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Testcontainers
@DataJpaTest(properties = {
        "spring.cloud.aws.s3.bucket.public=weiver-public",
        "spring.cloud.aws.s3.bucket.private=weiver-private",
        "weiver.speech.tts.s3-dir=interview-tts"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ApplicantWithdrawalDataService.class, ApplicantWithdrawalRepository.class, S3WithdrawalDeletionWorker.class,
        ApplicantWithdrawalDataServiceTest.JpaAuditingTestConfig.class})
@EnableConfigurationProperties(SpeechProperties.class)
class ApplicantWithdrawalDataServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @TestConfiguration
    @EnableJpaAuditing
    static class JpaAuditingTestConfig {
        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManager entityManager) {
            return new JPAQueryFactory(entityManager);
        }
    }

    @Autowired
    EntityManager entityManager;

    @Autowired
    ApplicantWithdrawalDataService withdrawalDataService;

    @Autowired
    S3WithdrawalDeletionRepository deletions;

    @Autowired
    S3WithdrawalDeletionWorker worker;

    @MockitoBean
    S3Client s3Client;

    @MockitoBean
    S3WithdrawalEraser eraser;

    @Test
    void 탈퇴_회원의_개인정보를_삭제하고_소유_파일만_파기_대기열에_남긴다() {
        String photoKey = "profiles/" + UUID.randomUUID() + ".png";
        String portfolioKey = "portfolios/" + UUID.randomUUID() + ".pdf";
        String supersededPortfolioKey = "portfolios/" + UUID.randomUUID() + ".pdf";
        Applicant target = persist(Applicant.builder()
                .email("withdraw@example.test").name("홍길동")
                .photoUrl("https://weiver-public.s3.ap-northeast-2.amazonaws.com/" + photoKey).build());
        Applicant other = persist(Applicant.builder().email("keep@example.test").build());
        EssayQuestion essayQuestion = persist(EssayQuestion.builder()
                .sequence(1).maxLength(300).question("자기소개").build());
        EssayAnswer targetAnswer = persist(EssayAnswer.builder()
                .applicant(target).essayQuestion(essayQuestion).answer("지원자 자기소개").build());
        EssayAnswer otherAnswer = persist(EssayAnswer.builder()
                .applicant(other).essayQuestion(essayQuestion).answer("다른 지원자 자기소개").build());
        ApplicantAgreement agreement = persist(ApplicantAgreement.builder().applicant(target)
                .privacyPolicy(true).sensitiveDataConsent(true).build());
        Certificate certificate = persist(Certificate.builder().applicant(target)
                .certificateName("자격증").issuer("발행처").acquisitionDate(LocalDate.now()).build());
        Portfolio portfolio = persist(Portfolio.builder().applicant(target)
                .fileKey("https://weiver-private.s3.ap-northeast-2.amazonaws.com/" + portfolioKey).build());
        ApplicantAnalysisSubmission submission = persist(ApplicantAnalysisSubmission.request(
                target, 1, UUID.randomUUID().toString(), Map.of(
                        "name", "홍길동",
                        "portfolio", Map.of("file", Map.of("bucket", "weiver-private", "key", supersededPortfolioKey))
                ), "hash",
                OffsetDateTime.now(), Duration.ofDays(1)));
        Inquiry inquiry = persist(Inquiry.builder().applicant(target).title("문의").content("문의 내용").build());
        InterviewSession session = persist(InterviewSession.builder().applicant(target).quarter("2026Q4")
                .transcript(List.of(InterviewTurnDTO.questionOnly("S_01", 1, "질문"))).build());
        InterviewErrorReport errorReport = persist(InterviewErrorReport.builder().interviewSession(session)
                .content("면접 오류").build());
        DetailAnalysisReport analysisReport = persist(DetailAnalysisReport.builder()
                .applicant(target).interviewSession(session).build());
        when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.AP_NORTHEAST_2).build());

        withdrawalDataService.purge(target);
        entityManager.flush();
        entityManager.clear();

        assertThat(entityManager.find(Applicant.class, target.getApplicantId())).isNull();
        assertThat(entityManager.find(EssayAnswer.class, targetAnswer.getAnswerId())).isNull();
        assertThat(entityManager.find(ApplicantAgreement.class, agreement.getApplicantAgreementId())).isNull();
        assertThat(entityManager.find(Certificate.class, certificate.getCertificateId())).isNull();
        assertThat(entityManager.find(Portfolio.class, portfolio.getPortfolioId())).isNull();
        assertThat(entityManager.find(ApplicantAnalysisSubmission.class, submission.getSubmissionId())).isNull();
        assertThat(entityManager.find(Inquiry.class, inquiry.getInquiryId())).isNull();
        assertThat(entityManager.find(InterviewSession.class, session.getInterviewId())).isNull();
        assertThat(entityManager.find(InterviewErrorReport.class, errorReport.getErrorReportId())).isNull();
        assertThat(entityManager.find(DetailAnalysisReport.class, analysisReport.getReportId())).isNull();
        assertThat(entityManager.find(Applicant.class, other.getApplicantId())).isNotNull();
        assertThat(entityManager.find(EssayAnswer.class, otherAnswer.getAnswerId())).isNotNull();
        assertThat(entityManager.find(EssayQuestion.class, essayQuestion.getQuestionId())).isNotNull();
        assertThat(deletions.findAll())
                .extracting(row -> new S3ObjectLocation(row.getBucket(), row.getObjectKey()))
                .containsExactlyInAnyOrder(
                        new S3ObjectLocation("weiver-public", photoKey),
                        new S3ObjectLocation("weiver-private", portfolioKey),
                        new S3ObjectLocation("weiver-private", supersededPortfolioKey),
                        new S3ObjectLocation("weiver-private", "interview-tts/" + session.getInterviewSessionId() + "/1.wav")
                );
        verifyNoInteractions(eraser);
    }

    @Test
    void 탈퇴_커밋_전에는_파기하지_않고_실패_시_수동_재등록한_작업을_다시_처리한다() {
        String key = "profiles/" + UUID.randomUUID() + ".png";
        Applicant applicant = persist(Applicant.builder()
                .email("withdraw@example.test")
                .photoUrl("https://weiver-public.s3.ap-northeast-2.amazonaws.com/" + key)
                .build());
        when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.AP_NORTHEAST_2).build());
        doThrow(new IllegalStateException("S3 오류")).doNothing().when(eraser).erase("weiver-public", key);

        withdrawalDataService.purge(applicant);
        worker.processNext();
        verifyNoInteractions(eraser);
        TestTransaction.flagForCommit();
        TestTransaction.end();

        worker.processNext();
        worker.processNext();
        verify(eraser, times(1)).erase("weiver-public", key);
        assertThat(entityManager.find(Applicant.class, applicant.getApplicantId())).isNull();
        S3WithdrawalDeletion failed = deletions.findAll().getFirst();
        assertThat(failed.getFailedAt()).isNotNull();
        assertThat(failed.getErrorType()).isEqualTo("IllegalStateException");
        assertThat(failed.getObjectKey()).isEqualTo(key);

        TestTransaction.start();
        assertThat(requeue(failed.getId(), failed.getFailedAt().minusSeconds(1))).isZero();
        assertThat(requeue(failed.getId(), failed.getFailedAt())).isEqualTo(1);
        TestTransaction.flagForCommit();
        TestTransaction.end();

        worker.processNext();
        verify(eraser, times(2)).erase("weiver-public", key);
        assertThat(deletions.findById(failed.getId())).isEmpty();
    }

    @Test
    void 탈퇴_롤백_시에는_파기_작업도_취소된다() {
        Applicant applicant = persist(Applicant.builder()
                .email("rollback@example.test")
                .photoUrl("https://weiver-public.s3.ap-northeast-2.amazonaws.com/profiles/" + UUID.randomUUID() + ".png")
                .build());
        when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.AP_NORTHEAST_2).build());

        withdrawalDataService.purge(applicant);
        TestTransaction.flagForRollback();
        TestTransaction.end();
        worker.processNext();

        assertThat(deletions.count()).isZero();
        verifyNoInteractions(eraser);
    }

    @Test
    void 소유권이_확인되지_않는_파일은_삭제하지_않는다() {
        Applicant applicant = persist(Applicant.builder()
                .email("withdraw@example.test")
                .photoUrl("https://weiver-public.s3.ap-northeast-2.amazonaws.com/banners/banner.png")
                .build());
        when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.AP_NORTHEAST_2).build());

        assertThatThrownBy(() -> withdrawalDataService.purge(applicant)).isInstanceOf(BusinessException.class);

        assertThat(entityManager.contains(applicant)).isTrue();
        assertThat(deletions.count()).isZero();
        verifyNoInteractions(eraser);
    }

    private int requeue(Long id, Instant failedAt) {
        return entityManager.createNativeQuery("""
                UPDATE s3_withdrawal_deletions
                SET failed_at = NULL, error_type = NULL
                WHERE id = :id AND failed_at = :failedAt
                """)
                .setParameter("id", id)
                .setParameter("failedAt", failedAt)
                .executeUpdate();
    }

    private <T> T persist(T entity) {
        entityManager.persist(entity);
        return entity;
    }
}
