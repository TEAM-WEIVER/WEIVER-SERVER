package com.weiver.analysis.repository;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(DetailAnalysisReportRepositoryTest.JpaAuditingTestConfig.class)
class DetailAnalysisReportRepositoryTest {

    @TestConfiguration
    @EnableJpaAuditing
    static class JpaAuditingTestConfig {
        @Bean
        public JPAQueryFactory jpaQueryFactory(EntityManager em) {
            return new JPAQueryFactory(em);
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 12, 1, 9, 0);

    @Autowired private DetailAnalysisReportRepository detailAnalysisReportRepository;
    @Autowired private InterviewSessionRepository interviewSessionRepository;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    @Test
    @DisplayName("리포트 목록 조회는 본인 리포트만 최근 면접 시작순으로 주고, 공고 없는 세션의 리포트는 뺀다")
    void findAllWithPostingByApplicantPublicId_FiltersAndOrders() {
        // given
        Applicant owner = applicantRepository.save(Applicant.builder().email("report-owner@weiver.com").build());
        Applicant other = applicantRepository.save(Applicant.builder().email("report-other@weiver.com").build());
        ApplicantJobPosting postingA = postingRepository.save(posting(owner, "회사 A"));
        ApplicantJobPosting postingB = postingRepository.save(posting(owner, "회사 B"));
        ApplicantJobPosting othersPosting = postingRepository.save(posting(other, "남의 회사"));
        InterviewSession aOld = reportedSession(owner, postingA, 4);
        InterviewSession b = reportedSession(owner, postingB, 3);
        InterviewSession aNew = reportedSession(owner, postingA, 5);
        InterviewSession legacy = reportedSession(owner, null, 2);
        InterviewSession others = reportedSession(other, othersPosting, 1);
        // 리포트가 없는 세션
        interviewSessionRepository.save(session(owner, postingA));
        entityManager.flush();
        setCreateTime(aOld, BASE);
        setCreateTime(b, BASE.plusHours(1));
        setCreateTime(aNew, BASE.plusHours(2));
        setCreateTime(legacy, BASE.plusHours(3));
        setCreateTime(others, BASE.plusHours(4));
        entityManager.clear();

        // when
        List<DetailAnalysisReport> reports =
                detailAnalysisReportRepository.findAllWithPostingByApplicantPublicId(owner.getPublicId());

        // then
        assertThat(reports).extracting(report -> report.getInterviewSession().getInterviewSessionId())
                .containsExactly(aNew.getInterviewSessionId(), b.getInterviewSessionId(), aOld.getInterviewSessionId());
        assertThat(reports).allSatisfy(report -> {
            assertThat(Hibernate.isInitialized(report.getInterviewSession())).isTrue();
            assertThat(Hibernate.isInitialized(report.getInterviewSession().getJobPosting())).isTrue();
        });
        assertThat(reports).extracting(report -> report.getInterviewSession().getJobPosting().getCompanyName())
                .containsExactly("회사 A", "회사 B", "회사 A");
        // jsonb에 저장한 기준별 점수(1~5)와 근거 목록이 그대로 읽힌다
        assertThat(reports).extracting(DetailAnalysisReport::getOverallScorePercentage).containsExactly(100, 60, 80);
        assertThat(reports.get(0).getEvidenceQuestionCodes("learning")).containsExactly("S_01_00");
    }

    @Test
    @DisplayName("리포트 목록 조회는 탈퇴한 구직자의 리포트를 주지 않는다")
    void findAllWithPostingByApplicantPublicId_ExcludesWithdrawnApplicant() {
        // given
        Applicant withdrawn = applicantRepository.save(Applicant.builder().email("report-withdrawn@weiver.com").build());
        ApplicantJobPosting posting = postingRepository.save(posting(withdrawn, "회사 A"));
        reportedSession(withdrawn, posting, 4);
        withdrawn.withdraw();
        entityManager.flush();
        entityManager.clear();

        // when & then
        assertThat(detailAnalysisReportRepository.findAllWithPostingByApplicantPublicId(withdrawn.getPublicId())).isEmpty();
    }

    @Test
    @DisplayName("공고별 리포트 조회는 그 공고로 시작한 세션의 리포트만 주고 세션을 함께 읽는다")
    void findAllByInterviewSessionJobPosting_FiltersByPosting() {
        // given
        Applicant owner = applicantRepository.save(Applicant.builder().email("posting-report@weiver.com").build());
        ApplicantJobPosting postingA = postingRepository.save(posting(owner, "회사 A"));
        ApplicantJobPosting postingB = postingRepository.save(posting(owner, "회사 B"));
        InterviewSession a1 = reportedSession(owner, postingA, 4);
        InterviewSession a2 = reportedSession(owner, postingA, 5);
        reportedSession(owner, postingB, 3);
        reportedSession(owner, null, 2);
        interviewSessionRepository.save(session(owner, postingA));
        entityManager.flush();
        entityManager.clear();

        // when
        List<DetailAnalysisReport> reports = detailAnalysisReportRepository.findAllByInterviewSession_JobPosting(postingA);

        // then
        assertThat(reports).extracting(report -> report.getInterviewSession().getInterviewSessionId())
                .containsExactlyInAnyOrder(a1.getInterviewSessionId(), a2.getInterviewSessionId());
        assertThat(reports).allSatisfy(report ->
                assertThat(Hibernate.isInitialized(report.getInterviewSession())).isTrue());
    }

    /** AI 평가 형식(criteria_summary.&lt;키&gt;.score, evidence[])으로 역량 하나와 기술 정확성에 같은 점수를 준 리포트. */
    private InterviewSession reportedSession(Applicant applicant, ApplicantJobPosting posting, int score) {
        InterviewSession session = interviewSessionRepository.save(session(applicant, posting));
        detailAnalysisReportRepository.save(DetailAnalysisReport.builder()
                .applicant(applicant)
                .interviewSession(session)
                .skillAnalysis(Map.of(
                        "criteria_summary", Map.of(
                                "learning", Map.of("score", score, "evidence_ids", List.of("ev_0001")),
                                "technical_accuracy", Map.of("score", score, "evidence_ids", List.of())),
                        "evidence", List.of(Map.of("id", "ev_0001", "question_code", "S_01_00",
                                "status", "active", "origin", "turn_observation"))))
                .cultureAnalysis(Map.of())
                .build());
        return session;
    }

    private ApplicantJobPosting posting(Applicant applicant, String companyName) {
        return ApplicantJobPosting.builder()
                .applicant(applicant)
                .companyName(companyName)
                .positionName("백엔드")
                .description("공고 내용")
                .build();
    }

    private InterviewSession session(Applicant applicant, ApplicantJobPosting posting) {
        return InterviewSession.builder()
                .applicant(applicant)
                .jobPosting(posting)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.REPORT_COMPLETED)
                .build();
    }

    private void setCreateTime(InterviewSession session, LocalDateTime createTime) {
        jdbcTemplate.update("UPDATE interview_sessions SET create_time = ? WHERE interview_id = ?",
                createTime, session.getInterviewId());
    }
}
