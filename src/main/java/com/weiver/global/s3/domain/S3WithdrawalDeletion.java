package com.weiver.global.s3.domain;

import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "s3_withdrawal_deletions", indexes = @Index(
        name = "ix_s3_withdrawal_deletions_pending", columnList = "failed_at,id"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class S3WithdrawalDeletion extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "bucket", nullable = false, updatable = false, length = 63)
    private String bucket;

    @Column(name = "object_key", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String objectKey;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "error_type", length = 120)
    private String errorType;

    public void markFailed(Instant failedAt, String errorType) {
        this.failedAt = failedAt;
        this.errorType = errorType;
    }
}
