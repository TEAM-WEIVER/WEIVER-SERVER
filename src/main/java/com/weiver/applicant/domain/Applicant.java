package com.weiver.applicant.domain;

import com.weiver.applicant.dto.request.put.ApplicantInfoRequestDTO;
import com.weiver.applicant.type.ApplicantStatus;
import com.weiver.applicant.type.ProfileSyncStatus;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.global.common.UserRole;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "applicants")
public class Applicant extends BaseTimeEntity {

    /** 면접 결과 제출 후 재응시까지의 대기 기간(개월). */
    private static final int INTERVIEW_COOLDOWN_MONTHS = 1;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "applicant_id")
    private Long applicantId;

    @Builder.Default
    @Column(name = "public_id", nullable = false, unique = true, updatable = false)
    private String publicId = UUID.randomUUID().toString();

    @Column(name = "email", unique = true, nullable = false)
    private String email;   // 이메일

    @Column(name = "password")
    private String password;    // 비밀번호

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false)
    private UserRole role = UserRole.APPLICANT;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ApplicantStatus status = ApplicantStatus.PENDING; // 회원 상태

    @Column(name = "name", nullable = true)
    private String name;    // 사용자 이름

    @Column(name = "phone_number", nullable = true)
    private String phoneNumber; // 연락처

    @Column(name = "birthday", columnDefinition = "DATE", nullable = true)
    private LocalDate birthday; // 생년월일

    @Column(name = "photo_url", columnDefinition = "TEXT", nullable = true)
    private String photoUrl;    // s3 프로필 이미지 경로

    @Column(name = "last_screening_at", nullable = true)
    private LocalDateTime lastScreeningAt;  // 마지막 분석

    @Column(name = "next_available_screening_at", nullable = true)
    private LocalDateTime nextAvailableScreeningAt; // 다음 분석 가능 시점

    @Column(name = "address", nullable = true)
    private String address;  // 주소

    /** 더 이상 읽거나 쓰지 않는다(상태 정본은 applicant_analysis_submissions). 운영 NOT NULL 컬럼이라 기본값만 남긴다. */
    @Deprecated
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "profile_sync_status", nullable = false, length = 50)
    private ProfileSyncStatus profileSyncStatus = ProfileSyncStatus.PENDING;

    /** 더 이상 읽거나 쓰지 않는다(요청 시각은 applicant_analysis_submissions.requested_at). */
    @Deprecated
    @Column(name = "profile_sync_requested_at")
    private OffsetDateTime profileSyncRequestedAt;

    /** 더 이상 읽거나 쓰지 않는다. */
    @Deprecated
    @Column(name = "profile_synced_at")
    private OffsetDateTime profileSyncedAt;

    /**
     * 현재 분석 제출 건의 submission_version. null이면 제출한 적이 없다.
     *
     * <p>updatable=false: 잠그지 않는 다른 갱신 경로(merge·dirty checking)가 읽을 때의 값으로 덮어쓰지 못하게 한다.
     * 값은 지원자 행 잠금을 쥔 제출 트랜잭션에서 {@code ApplicantRepository.updateCurrentSubmissionVersion}으로만 바꾼다.
     * (updatable은 DDL에 영향이 없다.)
     */
    @Column(name = "current_submission_version", updatable = false)
    private Integer currentSubmissionVersion;

    @Builder.Default
    @Column(nullable = false)
    private boolean deleted = false;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    /**
     * 정보 업데이트 편의메소드
     * */
    public void updateInfo(ApplicantInfoRequestDTO updateDTO, String photoUrl){
        this.photoUrl = photoUrl;
        this.name = updateDTO.name();
        this.email = updateDTO.email();
        this.phoneNumber = updateDTO.phoneNumber();
        this.address = updateDTO.address();
        this.birthday = updateDTO.birthday();
    }

    public void withdraw() {
        this.deleted = true;
        this.status = ApplicantStatus.WITHDRAWN;
        this.deletedAt = LocalDateTime.now();
    }

    public void activate() {
        this.status = ApplicantStatus.ACTIVE;
    }

    public void resetPendingPassword(String encodedPassword) {
        this.password = encodedPassword;
    }

    public boolean hasLocalPassword() {
        return password != null;
    }

    public void updatePassword(String encodedPassword) {
        this.password = encodedPassword;
    }

    /** 다음에 발급할 제출 버전. 제출한 적이 없으면 1이다. */
    public int nextSubmissionVersion() {
        return this.currentSubmissionVersion == null ? 1 : this.currentSubmissionVersion + 1;
    }

    /**
     * 관리 중인 엔티티의 현재 제출 버전을 DB에 반영한 값과 맞춘다. 이 필드는 updatable=false라 이 메서드만으로는
     * DB에 쓰이지 않는다. DB 갱신은 {@code ApplicantRepository.updateCurrentSubmissionVersion}이 한다.
     */
    public void pointToSubmission(int submissionVersion) {
        this.currentSubmissionVersion = submissionVersion;
    }

    /**
     * 면접 결과(분석) 제출 시각을 기록하고 다음 면접 가능 시점을 1개월 뒤로 설정한다.
     * 면접은 제출 시점 기준 1개월에 1회만 가능하며, 그 시점이 지나면 다시 응시할 수 있다.
     */
    public void markInterviewSubmitted(LocalDateTime submittedAt) {
        this.lastScreeningAt = Objects.requireNonNull(submittedAt, "submittedAt must not be null");
        this.nextAvailableScreeningAt = submittedAt.plusMonths(INTERVIEW_COOLDOWN_MONTHS);
    }

    /**
     * 면접 재응시 쿨다운이 끝났는지 여부. 한 번도 제출하지 않았으면 항상 가능하다.
     */
    public boolean isInterviewAvailableAt(LocalDateTime now) {
        return this.nextAvailableScreeningAt == null || !now.isBefore(this.nextAvailableScreeningAt);
    }
}
