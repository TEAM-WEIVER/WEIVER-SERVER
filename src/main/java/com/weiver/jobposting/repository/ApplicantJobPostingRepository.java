package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ApplicantJobPostingRepository extends JpaRepository<ApplicantJobPosting, Long> {

    // 단건 조회는 삭제한 공고(#277)도 돌려준다. 삭제 여부는 ApplicantJobPostingService가 판정한다.

    // 소유자 조건은 하위 쿼리에서 검사해 쓰기 잠금이 지원자 행까지 확장되지 않게 한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select p from ApplicantJobPosting p
            where p.publicId = :publicId and exists (
                select 1 from Applicant a
                where a = p.applicant and a.publicId = :applicantPublicId and a.deleted = false
            )
            """)
    Optional<ApplicantJobPosting> findOwnedForUpdate(
            @Param("publicId") String publicId, @Param("applicantPublicId") String applicantPublicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select p from ApplicantJobPosting p
            where p.publicId = :publicId and exists (
                select 1 from Applicant a
                where a = p.applicant and a.applicantId = :applicantId and a.deleted = false
            )
            """)
    Optional<ApplicantJobPosting> findForAnalysisUpdate(
            @Param("publicId") String publicId, @Param("applicantId") Long applicantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ApplicantJobPosting p where p.jobPostingId = :jobPostingId")
    Optional<ApplicantJobPosting> findByIdForUpdate(@Param("jobPostingId") Long jobPostingId);

    List<ApplicantJobPosting> findAllByApplicant_PublicIdAndApplicant_DeletedFalseAndDeletedAtIsNullOrderByJobPostingIdDesc(
            String applicantPublicId);

    Optional<ApplicantJobPosting> findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
            String publicId, String applicantPublicId);
}
