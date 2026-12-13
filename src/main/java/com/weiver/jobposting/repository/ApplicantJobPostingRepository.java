package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ApplicantJobPostingRepository extends JpaRepository<ApplicantJobPosting, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ApplicantJobPosting> findLockedByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
            String publicId, String applicantPublicId);

    List<ApplicantJobPosting> findAllByApplicant_PublicIdAndApplicant_DeletedFalseOrderByJobPostingIdDesc(
            String applicantPublicId);

    Optional<ApplicantJobPosting> findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
            String publicId, String applicantPublicId);
}
