package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingDocumentSubmission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PostingDocumentSubmissionRepository extends JpaRepository<PostingDocumentSubmission, Long> {

    /** 공고의 최신 제출본. 공고 행 잠금 아래에서 읽어야 다음 버전이 겹치지 않는다. */
    Optional<PostingDocumentSubmission> findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(Long jobPostingId);

    Optional<PostingDocumentSubmission> findByJobPosting_JobPostingIdAndSubmissionVersion(
            Long jobPostingId, int submissionVersion);

    /** 이 공고의 어떤 제출본이 해당 PDF 객체를 참조하는지. 포트폴리오 교체·삭제가 객체를 지우기 전에 본다. */
    boolean existsByJobPosting_JobPostingIdAndPortfolioFileKey(Long jobPostingId, String portfolioFileKey);
}
