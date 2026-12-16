package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PostingDocumentAnalysisRepository extends JpaRepository<PostingDocumentAnalysis, Long> {

    /** 완료 이벤트의 correlation_id(=요청 event_id)로 요청 행을 찾는다. */
    Optional<PostingDocumentAnalysis> findByEventId(String eventId);

    Optional<PostingDocumentAnalysis> findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
            Long jobPostingId, int jdVersion, int submissionVersion);

    /**
     * 공고의 최초 행. status=SUCCEEDED로 부르면 인정된 최초 성공이다(finished_at 오름차순, 같으면 PK 오름차순).
     * 완료 수신(이미 성공했는지)과 면접 준비 판정이 같은 쿼리를 쓴다.
     */
    Optional<PostingDocumentAnalysis> findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
            Long jobPostingId, PostingDocumentAnalysisStatus status);

    /** 공고의 가장 최근 서류 분석 요청 행(PK 내림차순). */
    Optional<PostingDocumentAnalysis> findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(Long jobPostingId);
}
