package com.weiver.auth.domain;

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
@Table(name = "kakao_unlink_receipts", indexes = @Index(columnList = "failed_at, id"))
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KakaoUnlinkReceipt extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "kakao_user_id", nullable = false, updatable = false)
    private Long kakaoUserId;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "failure_code")
    private String failureCode;

    public void markFailed(String errorCode, Instant time) {
        this.failureCode = errorCode;
        this.failedAt = time;
    }
}
