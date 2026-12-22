package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface PostingAnalysisAttemptRepository extends JpaRepository<PostingAnalysisAttempt, Long> {

    Optional<PostingAnalysisAttempt> findByEventId(String eventId);

    /** 공고 행 잠금 전에 엔티티를 1차 캐시에 올리지 않고 소유 공고 PK만 조회한다. */
    @Query("select a.postingId from PostingAnalysisAttempt a where a.eventId = :eventId")
    Optional<Long> findPostingIdByEventId(@Param("eventId") String eventId);

    // 잠금 대기 전에 입력 엔티티를 영속성 컨텍스트에 적재하지 않는다.
    @Query(value = """
            select job_posting_id from posting_jd_analyses where event_id = :eventId
            union all
            select job_posting_id from posting_document_analyses where event_id = :eventId
            """, nativeQuery = true)
    List<Long> findInputPostingIds(@Param("eventId") String eventId);

    @Query("""
            select j.eventId from PostingJdAnalysis j join j.posting p
            where j.status = REQUESTED and j.jdVersion = p.jdVersion and p.applicant.deleted = false
              and j.requestedAt <= :cutoff
              and not exists (select 1 from PostingAnalysisAttempt a where a.eventId = j.eventId)
            order by p.jobPostingId
            """)
    List<String> findMissingJdEvents(@Param("cutoff") OffsetDateTime cutoff);

    @Query("""
            select d.eventId from PostingDocumentAnalysis d join d.jobPosting p
            where d.status = REQUESTED and d.jdVersion = p.jdVersion and p.applicant.deleted = false
              and (d.deadlineAt <= :now or (d.deadlineAt is null and d.requestedAt <= :cutoff))
              and d.submissionVersion = (select max(s.submissionVersion) from PostingDocumentSubmission s
                                         where s.jobPosting = p)
              and not exists (select 1 from PostingAnalysisAttempt a where a.eventId = d.eventId)
            order by p.jobPostingId
            """)
    List<String> findMissingDocumentEvents(@Param("now") OffsetDateTime now, @Param("cutoff") OffsetDateTime cutoff);

    Optional<PostingAnalysisAttempt> findByPostingIdAndStageAndAcceptedTrue(Long postingId, Stage stage);

    Optional<PostingAnalysisAttempt> findFirstByPostingIdAndStageOrderByAttemptIdDesc(Long postingId, Stage stage);

    boolean existsByPostingIdAndStageAndStatus(Long postingId, Stage stage, Status status);

    boolean existsByPostingIdAndStageAndJdVersion(Long postingId, Stage stage, int jdVersion);

    boolean existsByPostingIdAndStageAndJdVersionAndSubmissionVersion(
            Long postingId, Stage stage, int jdVersion, int submissionVersion);

    List<PostingAnalysisAttempt> findAllByPostingIdAndStageOrderByAttemptIdAsc(Long postingId, Stage stage);

    @Query("""
            select a from PostingAnalysisAttempt a
            where a.stage = :stage
              and exists (select 1 from ApplicantJobPosting p
                          where p.jobPostingId = a.postingId and p.applicant.deleted = false)
              and a.status = com.weiver.jobposting.domain.PostingAnalysisAttempt.Status.REQUESTED
              and a.deadlineAt is not null
              and a.deadlineAt <= :now
            order by a.requestedAt asc, a.attemptId asc
            """)
    List<PostingAnalysisAttempt> findDelayedWithExplicitDeadline(
            @Param("stage") Stage stage, @Param("now") OffsetDateTime now);

    @Query("""
            select a from PostingAnalysisAttempt a
            where a.stage = :stage
              and exists (select 1 from ApplicantJobPosting p
                          where p.jobPostingId = a.postingId and p.applicant.deleted = false)
              and a.status = com.weiver.jobposting.domain.PostingAnalysisAttempt.Status.REQUESTED
              and ((a.deadlineAt is not null and a.deadlineAt <= :now)
                   or (a.deadlineAt is null and a.requestedAt <= :requestedCutoff))
            order by a.requestedAt asc, a.attemptId asc
            """)
    List<PostingAnalysisAttempt> findDelayedByDeadlineOrRequestedAt(
            @Param("stage") Stage stage,
            @Param("now") OffsetDateTime now,
            @Param("requestedCutoff") OffsetDateTime requestedCutoff);

    /** READ COMMITTED에서도 재시도 성공과 기존 입력의 대체 ID를 같은 스냅샷에서 읽는다. */
    @Query(value = """
            select coalesce(
                (select event_id from posting_analysis_attempts
                 where job_posting_id = :postingId and stage = :stage and accepted = true),
                (select input.event_id from posting_jd_analyses input
                 where :stage = 'JD' and job_posting_id = :postingId and status = 'SUCCEEDED'
                   and not exists (select 1 from posting_analysis_attempts a where a.event_id = input.event_id)
                 order by finished_at, jd_analysis_id limit 1),
                (select input.event_id from posting_document_analyses input
                 where :stage = 'DOCUMENT' and job_posting_id = :postingId and status = 'SUCCEEDED'
                   and not exists (select 1 from posting_analysis_attempts a where a.event_id = input.event_id)
                 order by finished_at, document_analysis_id limit 1))
            """, nativeQuery = true)
    Optional<String> findAcceptedEventId(@Param("postingId") Long postingId, @Param("stage") String stage);

    @Query(value = """
            select exists(select 1 from posting_jd_analyses where event_id = :eventId)
                or exists(select 1 from posting_document_analyses where event_id = :eventId)
            """, nativeQuery = true)
    boolean existsInputEventId(@Param("eventId") String eventId);
}
