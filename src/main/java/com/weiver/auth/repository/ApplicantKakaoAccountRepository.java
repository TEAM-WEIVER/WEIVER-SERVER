package com.weiver.auth.repository;

import com.weiver.auth.domain.ApplicantKakaoAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ApplicantKakaoAccountRepository extends JpaRepository<ApplicantKakaoAccount, Long> {

    // 연결 행이 아직 없더라도 가입·연결 확정과 웹훅이 같은 카카오 ID를 동시에 처리하지 않는다.
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(:kakaoUserId)", nativeQuery = true)
    int lockKakaoUser(@Param("kakaoUserId") long kakaoUserId);

    Optional<ApplicantKakaoAccount> findByKakaoUserId(Long kakaoUserId);

    Optional<ApplicantKakaoAccount> findByApplicant_ApplicantId(Long applicantId);

    boolean existsByApplicant_ApplicantId(Long applicantId);
}
