package com.weiver.jobposting.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.Objects;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "posting_jd_analyses", uniqueConstraints = @UniqueConstraint(
        name = "uk_posting_jd_version", columnNames = {"job_posting_id", "jd_version"}))
public class PostingJdAnalysis {

    public enum Status { REQUESTED, SUCCEEDED, FAILED }
    public enum JdStatus { OK, INSUFFICIENT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "jd_analysis_id")
    private Long jdAnalysisId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_posting_id", nullable = false, updatable = false)
    private ApplicantJobPosting posting;

    @Column(name = "jd_version", nullable = false, updatable = false)
    private int jdVersion;

    @Column(name = "event_id", length = 36, nullable = false, unique = true, updatable = false)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "jd_status")
    private JdStatus jdStatus;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result", columnDefinition = "jsonb")
    private PostingJdResult result;

    @Column(name = "error_stage")
    private String errorStage;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private OffsetDateTime requestedAt;

    @Column(name = "finished_at")
    private OffsetDateTime finishedAt;

    public PostingJdAnalysis(ApplicantJobPosting posting, int jdVersion, String eventId, OffsetDateTime requestedAt) {
        this.posting = posting;
        this.jdVersion = jdVersion;
        this.eventId = eventId;
        this.requestedAt = requestedAt;
        this.status = Status.REQUESTED;
    }

    public boolean isRequested() {
        return status == Status.REQUESTED;
    }

    public boolean isSucceeded() {
        return status == Status.SUCCEEDED;
    }

    public boolean isFailed() {
        return status == Status.FAILED;
    }

    public void succeed(JdStatus jdStatus, PostingJdResult result) {
        succeed(jdStatus, result, OffsetDateTime.now());
    }

    public void succeed(JdStatus jdStatus, PostingJdResult result, OffsetDateTime finishedAt) {
        requireRequested();
        this.status = Status.SUCCEEDED;
        this.jdStatus = jdStatus;
        this.result = result;
        this.finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
    }

    public void fail(String stage, String code) {
        fail(stage, code, OffsetDateTime.now());
    }

    public void fail(String stage, String code, OffsetDateTime finishedAt) {
        requireRequested();
        this.status = Status.FAILED;
        this.errorStage = stage;
        this.errorCode = code;
        this.finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
    }

    /** 서버가 성공 회신을 거절해 실패한 행인지. */
    public boolean isRejectedOnAcceptance() {
        return isFailed() && PostingDocumentAnalysis.RESULT_ACCEPTANCE_STAGE.equals(errorStage);
    }

    private void requireRequested() {
        if (!isRequested()) {
            throw new IllegalStateException("JD 분석이 REQUESTED 상태가 아닙니다: " + status);
        }
    }

    void reopenAfterFailure() {
        if (status != Status.FAILED) {
            throw new IllegalStateException("실패한 분석만 재시도할 수 있습니다.");
        }
        status = Status.REQUESTED;
        errorStage = errorCode = null;
        finishedAt = null;
    }
}
