package com.weiver.jobposting.domain;

import com.weiver.global.common.BaseTimeEntity;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * 공고별 지원 서류 분석(②) 요청 1건. 같은 공고의 JD 버전과 서류 제출본 버전을 한 조합으로 묶는다.
 *
 * <p>JD 결과를 기다리는 동안에는 행이 없다. 실제로 요청을 발행할 때 REQUESTED로 만든다. 결과 반영(#260)은
 * {@link #markSucceeded}·{@link #markFailed}로 하고, 회신은 {@link #isResultOf}로 요청 event_id와 대조한다.
 *
 * <p>제출본과는 (job_posting_id, submission_version), JD 분석과는 (job_posting_id, jd_version) 복합 FK로 이어
 * 다른 공고의 제출본이나 없는 JD 버전과 묶이지 않게 한다. 두 연관은 PK가 아닌 유일키를 참조하므로 LAZY로 적어도
 * 즉시 로딩될 수 있다(미확인). 목록 조회에서는 연관을 따라가지 말고 버전 컬럼을 쓴다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(
        name = "posting_document_analyses",
        uniqueConstraints = {
                // 같은 조합의 재요청 정책은 #207에서 정한다. 그 전까지는 조합당 한 행이다.
                @UniqueConstraint(
                        name = "uq_posting_document_analyses_combination",
                        columnNames = {"job_posting_id", "jd_version", "submission_version"}
                ),
                @UniqueConstraint(
                        name = "uq_posting_document_analyses_event_id",
                        columnNames = "event_id"
                )
        },
        indexes = @Index(
                name = "idx_posting_document_analyses_status_deadline",
                columnList = "status, deadline_at"
        )
)
public class PostingDocumentAnalysis extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "document_analysis_id")
    private Long documentAnalysisId;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_posting_id", nullable = false, updatable = false)
    private ApplicantJobPosting jobPosting;

    @Column(name = "jd_version", nullable = false, updatable = false)
    private int jdVersion;

    @Column(name = "submission_version", nullable = false, updatable = false)
    private int submissionVersion;

    /** 위 두 컬럼을 그대로 쓰는 복합 FK. 값은 jobPosting·submissionVersion 필드로만 쓴다. */
    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumns(value = {
            @JoinColumn(name = "job_posting_id", referencedColumnName = "job_posting_id",
                    insertable = false, updatable = false),
            @JoinColumn(name = "submission_version", referencedColumnName = "submission_version",
                    insertable = false, updatable = false)
    }, foreignKey = @ForeignKey(name = "fk_posting_document_analyses_submission"))
    private PostingDocumentSubmission submission;

    /** 공고·JD 버전 복합 FK. 요청 시점에 성공한 JD 분석만 연결한다. 값은 jobPosting·jdVersion 필드로만 쓴다. */
    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumns(value = {
            @JoinColumn(name = "job_posting_id", referencedColumnName = "job_posting_id",
                    insertable = false, updatable = false),
            @JoinColumn(name = "jd_version", referencedColumnName = "jd_version",
                    insertable = false, updatable = false)
    }, foreignKey = @ForeignKey(name = "fk_posting_document_analyses_jd_analysis"))
    private PostingJdAnalysis jdAnalysis;

    /** 요청 봉투의 event_id. 완료 이벤트의 correlation_id와 맞춰 본다. */
    @Column(name = "event_id", nullable = false, updatable = false, length = 36)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PostingDocumentAnalysisStatus status;

    /** AI가 회신한 직군 코드 원문. */
    @Column(name = "job", length = 50)
    private String job;

    /** AI가 회신한 직무 코드 원문. */
    @Column(name = "role", length = 50)
    private String role;

    /** AI가 회신한 portfolio_status 원문(pdf, none, unavailable). */
    @Column(name = "portfolio_status", length = 30)
    private String portfolioStatus;

    /** AI가 회신한 portfolio_issue 원문. */
    @Column(name = "portfolio_issue", length = 50)
    private String portfolioIssue;

    /** AI가 회신한 error.stage 원문. */
    @Column(name = "error_stage", length = 50)
    private String errorStage;

    /** AI가 회신한 error.code 원문. */
    @Column(name = "error_code", length = 50)
    private String errorCode;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private OffsetDateTime requestedAt;

    /** 응답 마감 시각. 마감 기준은 #207에서 정하므로 지금은 비워 둔다. */
    @Column(name = "deadline_at")
    private OffsetDateTime deadlineAt;

    @Column(name = "finished_at")
    private OffsetDateTime finishedAt;

    /** 같은 공고의 제출본과 성공한 JD 분석으로 요청 행을 만든다. */
    public static PostingDocumentAnalysis request(PostingDocumentSubmission submission, PostingJdAnalysis jdAnalysis,
                                                  String eventId, OffsetDateTime requestedAt) {
        Objects.requireNonNull(submission, "submission must not be null");
        Objects.requireNonNull(jdAnalysis, "jdAnalysis must not be null");
        if (jdAnalysis.getJdVersion() < 1) {
            throw new IllegalArgumentException("jdVersion must be positive");
        }
        if (!samePosting(submission.getJobPosting(), jdAnalysis.getPosting())) {
            throw new IllegalArgumentException("submission and jdAnalysis must belong to the same posting");
        }
        if (jdAnalysis.getStatus() != PostingJdAnalysis.Status.SUCCEEDED) {
            throw new IllegalStateException("jdAnalysis must be SUCCEEDED");
        }
        return PostingDocumentAnalysis.builder()
                .jobPosting(submission.getJobPosting())
                .submission(submission)
                .jdAnalysis(jdAnalysis)
                .jdVersion(jdAnalysis.getJdVersion())
                .submissionVersion(submission.getSubmissionVersion())
                .eventId(Objects.requireNonNull(eventId, "eventId must not be null"))
                .status(PostingDocumentAnalysisStatus.REQUESTED)
                .requestedAt(Objects.requireNonNull(requestedAt, "requestedAt must not be null"))
                .build();
    }

    private static boolean samePosting(ApplicantJobPosting left, ApplicantJobPosting right) {
        return left == right || (left != null && right != null && left.getJobPostingId() != null
                && left.getJobPostingId().equals(right.getJobPostingId()));
    }

    public boolean isRequested() {
        return status == PostingDocumentAnalysisStatus.REQUESTED;
    }

    public boolean isSucceeded() {
        return status == PostingDocumentAnalysisStatus.SUCCEEDED;
    }

    /** 완료 이벤트의 correlation_id가 이 요청의 event_id와 같은지. */
    public boolean isResultOf(String correlationId) {
        return eventId.equals(correlationId);
    }

    /** 요청한 공고·두 버전과 회신의 값이 같은지. */
    public boolean matches(String postingPublicId, int jdVersion, int submissionVersion) {
        return jobPosting.getPublicId().equals(postingPublicId)
                && this.jdVersion == jdVersion
                && this.submissionVersion == submissionVersion;
    }

    /** 성공 회신을 반영한다. AI가 보낸 값은 원문 그대로 저장한다. */
    public void markSucceeded(String job, String role, String portfolioStatus, String portfolioIssue,
                              OffsetDateTime finishedAt) {
        requireRequested();
        this.status = PostingDocumentAnalysisStatus.SUCCEEDED;
        this.job = job;
        this.role = role;
        this.portfolioStatus = portfolioStatus;
        this.portfolioIssue = portfolioIssue;
        this.finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
    }

    /** 실패 회신을 반영한다. error.stage·error.code는 원문 그대로 저장한다. */
    public void markFailed(String errorStage, String errorCode, String portfolioStatus, String portfolioIssue,
                           OffsetDateTime finishedAt) {
        requireRequested();
        this.status = PostingDocumentAnalysisStatus.FAILED;
        this.errorStage = errorStage;
        this.errorCode = errorCode;
        this.portfolioStatus = portfolioStatus;
        this.portfolioIssue = portfolioIssue;
        this.finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
    }

    private void requireRequested() {
        if (!isRequested()) {
            throw new IllegalStateException("posting document analysis is not REQUESTED: " + status);
        }
    }
}
