package com.weiver.interview.repository;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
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
@Import(InterviewSessionRepositoryTest.JpaAuditingTestConfig.class)
class InterviewSessionRepositoryTest {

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

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 1, 9, 0);

    @Autowired
    private InterviewSessionRepository interviewSessionRepository;

    @Autowired
    private ApplicantRepository applicantRepository;

    @Autowired
    private ApplicantJobPostingRepository postingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Test
    @DisplayName("V1: 세션에 job_posting_id를 저장하고 공고별 목록은 시작 시각 내림차순(동률이면 interview_id 내림차순)이다")
    void findAllByJobPosting_FiltersByPostingAndOrdersByStartTime() {
        // given
        Applicant applicant = applicantRepository.save(Applicant.builder().email("posting-session@weiver.com").build());
        ApplicantJobPosting postingA = postingRepository.save(posting(applicant, "회사 A"));
        ApplicantJobPosting postingB = postingRepository.save(posting(applicant, "회사 B"));
        InterviewSession aOld = interviewSessionRepository.save(postingSession(applicant, postingA));
        InterviewSession aTieFirst = interviewSessionRepository.save(postingSession(applicant, postingA));
        InterviewSession aTieSecond = interviewSessionRepository.save(postingSession(applicant, postingA));
        InterviewSession b = interviewSessionRepository.save(postingSession(applicant, postingB));
        // 공고 없는 기존 세션: job_posting_id가 NULL이다
        InterviewSession legacy = interviewSessionRepository.save(session(applicant, InterviewSessionStatus.REPORT_COMPLETED,
                null, null, null));
        entityManager.flush();
        setCreateTime(aOld, BASE);
        setCreateTime(aTieFirst, BASE.plusHours(1));
        setCreateTime(aTieSecond, BASE.plusHours(1));
        setCreateTime(b, BASE.plusHours(2));
        setCreateTime(legacy, BASE.plusHours(3));
        entityManager.clear();

        // when
        List<InterviewSession> listA = interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(postingA);
        List<InterviewSession> listB = interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(postingB);

        // then
        assertThat(listA).extracting(InterviewSession::getInterviewId)
                .containsExactly(aTieSecond.getInterviewId(), aTieFirst.getInterviewId(), aOld.getInterviewId());
        assertThat(listB).extracting(InterviewSession::getInterviewId).containsExactly(b.getInterviewId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM interview_sessions WHERE interview_id = ?", Long.class, aOld.getInterviewId()))
                .isEqualTo(postingA.getJobPostingId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM interview_sessions WHERE interview_id = ?", Long.class, legacy.getInterviewId()))
                .isNull();
        assertThat(listA).extracting(InterviewSession::getInterviewId).doesNotContain(legacy.getInterviewId());
        assertThat(listB).extracting(InterviewSession::getInterviewId).doesNotContain(legacy.getInterviewId());
    }

    @Test
    @DisplayName("V1: 세션 상세는 세션 UUID와 지원자 publicId가 모두 맞을 때만 조회된다")
    void findByInterviewSessionIdAndApplicantPublicId_RequiresOwner() {
        // given
        Applicant owner = applicantRepository.save(Applicant.builder().email("owner-session@weiver.com").build());
        Applicant other = applicantRepository.save(Applicant.builder().email("other-session@weiver.com").build());
        ApplicantJobPosting posting = postingRepository.save(posting(owner, "회사 A"));
        InterviewSession session = interviewSessionRepository.save(postingSession(owner, posting));
        entityManager.flush();
        entityManager.clear();

        // when & then
        assertThat(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), owner.getPublicId()))
                .hasValueSatisfying(found -> assertThat(found.getJobPosting().getPublicId()).isEqualTo(posting.getPublicId()));
        assertThat(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), other.getPublicId())).isEmpty();
    }

    @Test
    @DisplayName("V1: 공고별 목록 인덱스 idx_interview_sessions_job_posting_created가 (job_posting_id, create_time)으로 생성된다")
    void postingCreatedIndex_IsCreated() {
        // when
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE tablename = 'interview_sessions' AND indexname = ?",
                "idx_interview_sessions_job_posting_created");

        // then
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("indexdef").toString()).contains("(job_posting_id, create_time)");
    }

    @Test
    @DisplayName("면접 대기 집계: 상태별로 세고, 상태마다 해당 요청 시각 컬럼의 가장 이른 값을 찾으며 null은 건너뛴다")
    void interviewPendingAggregation_CountsByStatusAndFindsOldestPerColumn() {
        // given
        Applicant applicant = applicantRepository.save(Applicant.builder()
                .email("interview@weiver.com")
                .password("encodedPassword")
                .build());

        InterviewSession waitingOld = session(applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                BASE, null, null);
        InterviewSession waitingNew = session(applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                BASE.plusHours(1), null, null);
        // 배포 전부터 대기 중이라 요청 시각이 없는 행: 건수에만 들어간다.
        InterviewSession waitingWithoutRequestedAt = session(applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                null, null, null);

        // 스크립트 저장 대기: 이전 단계의 질문 요청 시각이 더 이르지만 저장 요청 시각 컬럼만 본다.
        InterviewSession transcriptPending = session(applicant, InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED,
                BASE.minusDays(3), BASE.plusHours(2), null);
        InterviewSession reportPending = session(applicant, InterviewSessionStatus.REPORT_REQUESTED,
                BASE.minusDays(3), BASE.minusDays(2), BASE.plusHours(3));

        // 대기 상태가 아닌 행: 요청 시각이 있어도 집계에서 빠진다.
        InterviewSession completed = session(applicant, InterviewSessionStatus.REPORT_COMPLETED,
                BASE.minusDays(5), BASE.minusDays(5), BASE.minusDays(5));

        interviewSessionRepository.saveAll(List.of(
                waitingOld, waitingNew, waitingWithoutRequestedAt, transcriptPending, reportPending, completed));

        // when & then
        assertThat(interviewSessionRepository.countBySessionStatus(InterviewSessionStatus.WAITING_FOR_QUESTION))
                .isEqualTo(3);
        assertThat(interviewSessionRepository.findOldestQuestionRequestedAt(InterviewSessionStatus.WAITING_FOR_QUESTION))
                .hasValue(BASE);

        assertThat(interviewSessionRepository.countBySessionStatus(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED))
                .isEqualTo(1);
        assertThat(interviewSessionRepository.findOldestTranscriptSaveRequestedAt(
                InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED))
                .hasValue(BASE.plusHours(2));

        assertThat(interviewSessionRepository.countBySessionStatus(InterviewSessionStatus.REPORT_REQUESTED))
                .isEqualTo(1);
        assertThat(interviewSessionRepository.findOldestReportRequestedAt(InterviewSessionStatus.REPORT_REQUESTED))
                .hasValue(BASE.plusHours(3));
    }

    @Test
    @DisplayName("면접 대기 집계: 대기 세션이 없으면 건수는 0이고 최장 대기 시각은 없다")
    void interviewPendingAggregation_ReturnsZeroAndEmpty_WhenNothingPending() {
        // given
        // (저장된 세션 없음)

        // when & then
        assertThat(interviewSessionRepository.countBySessionStatus(InterviewSessionStatus.REPORT_REQUESTED))
                .isZero();
        assertThat(interviewSessionRepository.findOldestReportRequestedAt(InterviewSessionStatus.REPORT_REQUESTED))
                .isEmpty();
    }

    @Test
    @DisplayName("재요청 후보: 상태와 요청 횟수가 맞고 마지막 요청이 기준 시각 이전인 세션만 찾으며, 탈퇴한 지원자는 뺀다")
    void findStalledSessionIds_FiltersByStatusAttemptAndCutoff() {
        // given
        Applicant applicant = applicantRepository.save(Applicant.builder().email("stalled@weiver.com").build());
        Applicant withdrawn = applicantRepository.save(
                Applicant.builder().email("withdrawn@weiver.com").deleted(true).build());
        InterviewSessionStatus waiting = InterviewSessionStatus.WAITING_FOR_QUESTION;
        InterviewSession legacy = interviewSessionRepository.save(requested(applicant, waiting, null, null));
        InterviewSession firstDue = interviewSessionRepository.save(requested(applicant, waiting, 1, BASE));
        InterviewSession secondDue = interviewSessionRepository.save(requested(applicant, waiting, 2, BASE));
        InterviewSession beyondLimit = interviewSessionRepository.save(requested(applicant, waiting, 5, BASE));
        interviewSessionRepository.saveAll(List.of(
                requested(applicant, waiting, 1, BASE.plusSeconds(1)),
                requested(applicant, InterviewSessionStatus.REPORT_REQUESTED, 1, BASE),
                requested(applicant, InterviewSessionStatus.FAILED, 1, BASE),
                requested(withdrawn, waiting, 1, BASE)));

        // when & then
        assertThat(interviewSessionRepository.findStalledSessionIds(waiting, 1, 3, BASE, Limit.of(50)))
                .containsExactly(legacy.getInterviewSessionId(), firstDue.getInterviewSessionId());
        assertThat(interviewSessionRepository.findStalledSessionIds(waiting, 2, 3, BASE, Limit.of(50)))
                .containsExactly(secondDue.getInterviewSessionId());
        assertThat(interviewSessionRepository.findStalledSessionIds(waiting, 3, 3, BASE, Limit.of(50)))
                .containsExactly(beyondLimit.getInterviewSessionId());
        assertThat(interviewSessionRepository.findStalledSessionIds(waiting, 1, 3, BASE, Limit.of(1)))
                .containsExactly(legacy.getInterviewSessionId());
    }

    @Test
    @DisplayName("면접 대기 집계: 다시 요청해도 최초 요청 시각을 돌려준다")
    void interviewPendingAggregation_KeepsFirstRequestAfterRerequest() {
        // given
        Applicant applicant = applicantRepository.save(Applicant.builder().email("rerequested@weiver.com").build());
        InterviewSession session = interviewSessionRepository.save(
                session(applicant, InterviewSessionStatus.WAITING_FOR_QUESTION, BASE, null, null));

        // when
        session.markRerequested(BASE.plusHours(1));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(interviewSessionRepository.findOldestQuestionRequestedAt(InterviewSessionStatus.WAITING_FOR_QUESTION))
                .hasValue(BASE);
        InterviewSession found = interviewSessionRepository.findByInterviewSessionId(session.getInterviewSessionId())
                .orElseThrow();
        assertThat(found.getAiRequestAttempts()).isEqualTo(2);
        assertThat(found.getAiLastRequestedAt()).isEqualTo(BASE.plusHours(1));
    }

    private InterviewSession requested(
            Applicant applicant, InterviewSessionStatus status, Integer attempts, LocalDateTime lastRequestedAt) {
        return InterviewSession.builder().applicant(applicant).quarter("2026Q4").sessionStatus(status)
                .aiRequestAttempts(attempts).aiLastRequestedAt(lastRequestedAt).build();
    }

    private ApplicantJobPosting posting(Applicant applicant, String companyName) {
        return ApplicantJobPosting.builder()
                .applicant(applicant)
                .companyName(companyName)
                .positionName("백엔드")
                .description("공고 내용")
                .build();
    }

    private InterviewSession postingSession(Applicant applicant, ApplicantJobPosting posting) {
        return InterviewSession.builder()
                .applicant(applicant)
                .jobPosting(posting)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.WAITING_FOR_QUESTION)
                .build();
    }

    private void setCreateTime(InterviewSession session, LocalDateTime createTime) {
        jdbcTemplate.update("UPDATE interview_sessions SET create_time = ? WHERE interview_id = ?",
                createTime, session.getInterviewId());
    }

    private InterviewSession session(
            Applicant applicant,
            InterviewSessionStatus status,
            LocalDateTime questionRequestedAt,
            LocalDateTime transcriptSaveRequestedAt,
            LocalDateTime reportRequestedAt
    ) {
        return InterviewSession.builder()
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(status)
                .questionRequestedAt(questionRequestedAt)
                .transcriptSaveRequestedAt(transcriptSaveRequestedAt)
                .reportRequestedAt(reportRequestedAt)
                .build();
    }
}
