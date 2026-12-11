package com.weiver.auth.repository;

import com.weiver.auth.domain.KakaoUnlinkReceipt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface KakaoUnlinkReceiptRepository extends JpaRepository<KakaoUnlinkReceipt, Long> {

    @Query(value = """
            SELECT *
            FROM kakao_unlink_receipts
            WHERE failed_at IS NULL
            ORDER BY id
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<KakaoUnlinkReceipt> lockNextPending();
}
