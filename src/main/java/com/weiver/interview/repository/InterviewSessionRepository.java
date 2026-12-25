package com.weiver.interview.repository;

import com.weiver.applicant.domain.Applicant;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface InterviewSessionRepository extends JpaRepository<InterviewSession, Long> {
    List<InterviewSession> findAllByApplicantOrderByCreateTimeDesc(Applicant applicant);
    Optional<InterviewSession> findByInterviewSessionId(UUID interviewSessionId);

    /**
     * AI 회신 처리와 재요청용: 세션 행을 비관적 쓰기 잠금으로 조회한다. 지원자 행도 잠글 때는 지원자를 먼저 잠근다(순서 고정).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM InterviewSession s WHERE s.interviewSessionId = :interviewSessionId")
    Optional<InterviewSession> findWithLockByInterviewSessionId(@Param("interviewSessionId") UUID interviewSessionId);

    /** 공고별 세션 목록: 최근 시작순, 시작 시각이 같으면 나중에 만든 행이 먼저다. */
    List<InterviewSession> findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(ApplicantJobPosting jobPosting);

    /** 공고 삭제 전 검사용: 그 공고로 시작한 세션 중 해당 상태인 것이 있는지. */
    boolean existsByJobPostingAndSessionStatusIn(
            ApplicantJobPosting jobPosting, Collection<InterviewSessionStatus> sessionStatuses);

    /** 본인 세션 상세. 타인 세션은 비어 있는 결과로 돌려 존재를 숨긴다. */
    @EntityGraph(attributePaths = "jobPosting")
    Optional<InterviewSession> findByInterviewSessionIdAndApplicant_PublicId(UUID interviewSessionId, String applicantPublicId);

    /**
     * 재요청 후보: 해당 상태에서 {@code attempts}번 요청했고 마지막 요청이 {@code cutoff} 이전인 세션 ID. 탈퇴한 지원자는 뺀다.
     * 요청 기록이 없는 세션은 1번 요청하고 오래 기다린 것으로 본다. 횟수가 {@code maxAttempts}보다 크면 {@code maxAttempts}로 본다.
     */
    @Query("""
            SELECT s.interviewSessionId FROM InterviewSession s
            WHERE s.sessionStatus = :status
              AND s.applicant.deleted = false
              AND LEAST(COALESCE(s.aiRequestAttempts, 1), :maxAttempts) = :attempts
              AND (s.aiLastRequestedAt IS NULL OR s.aiLastRequestedAt <= :cutoff)
            ORDER BY s.interviewId
            """)
    List<UUID> findStalledSessionIds(
            @Param("status") InterviewSessionStatus status,
            @Param("attempts") int attempts,
            @Param("maxAttempts") int maxAttempts,
            @Param("cutoff") LocalDateTime cutoff,
            Limit limit);

    /** 대기 지표용: 해당 상태인 면접 세션 수. */
    long countBySessionStatus(InterviewSessionStatus sessionStatus);

    // 대기 지표용: 상태마다 그 상태의 요청 시각 컬럼에서 가장 이른 값을 찾는다. 요청 시각이 null인 행은 MIN에서 빠진다.

    @Query("SELECT MIN(s.questionRequestedAt) FROM InterviewSession s WHERE s.sessionStatus = :status")
    Optional<LocalDateTime> findOldestQuestionRequestedAt(@Param("status") InterviewSessionStatus status);

    @Query("SELECT MIN(s.transcriptSaveRequestedAt) FROM InterviewSession s WHERE s.sessionStatus = :status")
    Optional<LocalDateTime> findOldestTranscriptSaveRequestedAt(@Param("status") InterviewSessionStatus status);

    @Query("SELECT MIN(s.reportRequestedAt) FROM InterviewSession s WHERE s.sessionStatus = :status")
    Optional<LocalDateTime> findOldestReportRequestedAt(@Param("status") InterviewSessionStatus status);
}
