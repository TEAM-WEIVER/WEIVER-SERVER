package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ApplicantJobPostingRepository extends JpaRepository<ApplicantJobPosting, Long> {

    Optional<ApplicantJobPosting> findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
            String publicId, String applicantPublicId);
}
