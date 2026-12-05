package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ApplicantJobPostingRepository extends JpaRepository<ApplicantJobPosting, Long> {

    List<ApplicantJobPosting> findAllByApplicant_PublicIdAndApplicant_DeletedFalseOrderByJobPostingIdDesc(
            String applicantPublicId);

    Optional<ApplicantJobPosting> findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(
            String publicId, String applicantPublicId);
}
