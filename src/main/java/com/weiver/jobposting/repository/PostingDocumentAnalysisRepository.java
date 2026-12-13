package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PostingDocumentAnalysisRepository extends JpaRepository<PostingDocumentAnalysis, Long> {

    /** 완료 이벤트의 correlation_id(=요청 event_id)로 요청 행을 찾는다. */
    Optional<PostingDocumentAnalysis> findByEventId(String eventId);

    Optional<PostingDocumentAnalysis> findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
            Long jobPostingId, int jdVersion, int submissionVersion);
}
