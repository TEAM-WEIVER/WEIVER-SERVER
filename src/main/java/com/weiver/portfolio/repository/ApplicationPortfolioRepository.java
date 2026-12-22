package com.weiver.portfolio.repository;

import com.weiver.portfolio.domain.ApplicationPortfolio;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ApplicationPortfolioRepository extends JpaRepository<ApplicationPortfolio, Long> {

    Optional<ApplicationPortfolio> findByJobPosting_JobPostingId(Long jobPostingId);

    boolean existsByJobPosting_JobPostingId(Long jobPostingId);
}
