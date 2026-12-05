package com.weiver.portfolio.repository;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.portfolio.domain.ApplicationPortfolio;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ApplicationPortfolioRepository extends JpaRepository<ApplicationPortfolio, Long> {

    Optional<ApplicationPortfolio> findByJobPosting_JobPostingId(Long jobPostingId);

    boolean existsByJobPosting_JobPostingId(Long jobPostingId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select posting from ApplicantJobPosting posting where posting.jobPostingId = :jobPostingId")
    Optional<ApplicantJobPosting> lockPosting(@Param("jobPostingId") Long jobPostingId);
}
