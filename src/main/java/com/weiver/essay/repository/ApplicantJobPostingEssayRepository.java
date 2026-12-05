package com.weiver.essay.repository;

import com.weiver.essay.domain.ApplicantJobPostingEssay;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ApplicantJobPostingEssayRepository extends JpaRepository<ApplicantJobPostingEssay, Long> {

    Optional<ApplicantJobPostingEssay> findByJobPosting_JobPostingId(Long jobPostingId);
}
