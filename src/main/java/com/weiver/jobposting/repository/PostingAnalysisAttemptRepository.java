package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PostingAnalysisAttemptRepository extends JpaRepository<PostingAnalysisAttempt, Long> {

    Optional<PostingAnalysisAttempt> findByEventId(String eventId);

    Optional<PostingAnalysisAttempt> findByPostingIdAndStageAndAcceptedTrue(Long postingId, Stage stage);

    Optional<PostingAnalysisAttempt> findFirstByPostingIdAndStageOrderByAttemptIdDesc(Long postingId, Stage stage);
}
