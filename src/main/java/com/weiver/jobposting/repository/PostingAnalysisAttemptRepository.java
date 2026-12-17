package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PostingAnalysisAttemptRepository extends JpaRepository<PostingAnalysisAttempt, Long> {

    Optional<PostingAnalysisAttempt> findByEventId(String eventId);

    Optional<PostingAnalysisAttempt> findByPostingIdAndStageAndAcceptedTrue(Long postingId, Stage stage);

    Optional<PostingAnalysisAttempt> findFirstByPostingIdAndStageOrderByAttemptIdDesc(Long postingId, Stage stage);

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
