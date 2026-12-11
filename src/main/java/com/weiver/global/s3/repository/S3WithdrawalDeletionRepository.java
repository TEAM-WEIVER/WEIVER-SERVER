package com.weiver.global.s3.repository;

import com.weiver.global.s3.domain.S3WithdrawalDeletion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface S3WithdrawalDeletionRepository extends JpaRepository<S3WithdrawalDeletion, Long> {

    @Query(value = """
            SELECT *
            FROM s3_withdrawal_deletions
            WHERE failed_at IS NULL
            ORDER BY id
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<S3WithdrawalDeletion> lockNextPending();
}
