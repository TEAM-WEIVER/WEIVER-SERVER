package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.PostingJdAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PostingJdAnalysisRepository extends JpaRepository<PostingJdAnalysis, Long> {

    Optional<PostingJdAnalysis> findByPosting_JobPostingIdAndJdVersion(Long postingId, int jdVersion);

    /** 공고 수정 이후 과거 버전을 넘겨도 성공 결과를 반환하지 않는다. */
    @Query("""
            select a from PostingJdAnalysis a join a.posting p
            where p.jobPostingId = :postingId and p.jdVersion = :jdVersion
              and a.jdVersion = p.jdVersion and a.status = SUCCEEDED
            """)
    Optional<PostingJdAnalysis> findCurrent(@Param("postingId") Long postingId, @Param("jdVersion") int jdVersion);
}
