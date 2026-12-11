package com.weiver.analysis.repository;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DetailAnalysisReportRepository extends JpaRepository<DetailAnalysisReport, Long> {
    Optional<DetailAnalysisReport> findTopByApplicant_PublicIdOrderByCreateTimeDesc(String applicantPublicId);
    Optional<DetailAnalysisReport> findByInterviewSession_InterviewSessionId(UUID interviewSessionId);

    /** 공고별 세션 목록의 점수용: 그 공고로 시작한 세션의 리포트를 한 번에 읽는다. */
    @EntityGraph(attributePaths = "interviewSession")
    List<DetailAnalysisReport> findAllByInterviewSession_JobPosting(ApplicantJobPosting jobPosting);

    /**
     * 리포트 목록용: 구직자의 리포트를 세션·공고와 함께 최근 면접 시작순으로 읽는다.
     * 공고에 연결되지 않은 세션(#234 이전)의 리포트는 inner join으로 빠진다.
     * 공고 조회와 같게 탈퇴한 구직자의 리포트는 나오지 않는다.
     */
    @Query("""
            select r from DetailAnalysisReport r
            join fetch r.interviewSession s
            join fetch s.jobPosting p
            where r.applicant.publicId = :applicantPublicId
              and r.applicant.deleted = false
            order by s.createTime desc, s.interviewId desc
            """)
    List<DetailAnalysisReport> findAllWithPostingByApplicantPublicId(@Param("applicantPublicId") String applicantPublicId);
}
