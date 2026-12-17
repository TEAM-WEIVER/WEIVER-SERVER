package com.weiver.jobposting.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;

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

    public void succeed(JdStatus jdStatus, PostingJdResult result) {
        this.status = Status.SUCCEEDED;
        this.jdStatus = jdStatus;
        this.result = result;
        this.finishedAt = OffsetDateTime.now();
    }

    public void fail(String stage, String code) {
        this.status = Status.FAILED;
        this.errorStage = stage;
        this.errorCode = code;
        this.finishedAt = OffsetDateTime.now();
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
