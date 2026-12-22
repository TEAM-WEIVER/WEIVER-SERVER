package com.weiver.jobposting.domain;

import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

/** 요청 한 번의 이력. 입력 행의 eventId와 requestedAt은 최초 요청 값으로 유지한다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "posting_analysis_attempts", uniqueConstraints = @UniqueConstraint(
        name = "uk_posting_stage_accepted", columnNames = {"job_posting_id", "stage", "accepted"}),
        indexes = @Index(name = "idx_posting_attempt_latest", columnList = "job_posting_id, stage, attempt_id"))
@Check(constraints = "(accepted is null or (accepted = true and status = 'SUCCEEDED'))"
        + " and (stage = 'JD' or submission_version is not null)")
public class PostingAnalysisAttempt {

    /** DB 커밋 후 RabbitMQ 발행 단계에서 미전달이 확정됐을 때 error_stage에 기록하는 값. */
    public static final String EVENT_PUBLISH_STAGE = "EVENT_PUBLISH";
    public static final String BROKER_SEND_FAILED_CODE = "BROKER_SEND_FAILED";
    public static final String BROKER_NACKED_CODE = "BROKER_NACKED";

    /** 응답 지연 대조·복구 절차로 미수신 또는 유실이 확정됐을 때 error_stage에 기록하는 값. */
    public static final String RECOVERY_RECONCILIATION_STAGE = "RECOVERY_RECONCILIATION";
    public static final String AI_REQUEST_NOT_FOUND_CODE = "AI_REQUEST_NOT_FOUND";
    public static final String CONFIRMED_LOST_CODE = "CONFIRMED_LOST";

    public enum Stage { JD, DOCUMENT }
    public enum Status { REQUESTED, SUCCEEDED, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "attempt_id")
    private Long attemptId;

    @Column(name = "job_posting_id", nullable = false, updatable = false)
    private Long postingId;

    @Column(name = "jd_version", nullable = false, updatable = false)
    private int jdVersion;

    @Column(name = "submission_version", updatable = false)
    private Integer submissionVersion;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumns({
            @JoinColumn(name = "job_posting_id", referencedColumnName = "job_posting_id", insertable = false, updatable = false),
            @JoinColumn(name = "jd_version", referencedColumnName = "jd_version", insertable = false, updatable = false)
    })
    private PostingJdAnalysis jdAnalysis;

    /** JD를 기다리는 동안에도 버튼에서 선택한 제출본을 보존한다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumns({
            @JoinColumn(name = "job_posting_id", referencedColumnName = "job_posting_id", insertable = false, updatable = false),
            @JoinColumn(name = "submission_version", referencedColumnName = "submission_version", insertable = false, updatable = false)
    })
    private PostingDocumentSubmission submission;

    @Column(name = "event_id", nullable = false, unique = true, updatable = false, length = 36)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Stage stage;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    /** PostgreSQL 유일 키에서 NULL은 여러 건 허용한다. 최초 성공만 TRUE다. */
    private Boolean accepted;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private OffsetDateTime requestedAt;
    private OffsetDateTime deadlineAt;
    private OffsetDateTime finishedAt;
    private String errorStage;
    private String errorCode;
    @Column(length = 50)
    private String job;
    @Column(length = 50)
    private String role;
    private String portfolioIssue;
    private String portfolioStatus;

    private PostingAnalysisAttempt(PostingJdAnalysis jd, PostingDocumentSubmission submission,
                                   Stage stage, String eventId, OffsetDateTime requestedAt) {
        this.postingId = jd.getPosting().getJobPostingId();
        this.jdAnalysis = jd;
        this.jdVersion = jd.getJdVersion();
        if (submission != null) {
            if (!Objects.equals(postingId, submission.getJobPosting().getJobPostingId())) {
                throw new IllegalArgumentException("공고가 다른 제출본입니다.");
            }
            this.submission = submission;
            this.submissionVersion = submission.getSubmissionVersion();
        }
        this.stage = stage;
        this.eventId = Objects.requireNonNull(eventId);
        this.requestedAt = Objects.requireNonNull(requestedAt);
        this.status = Status.REQUESTED;
    }

    public static PostingAnalysisAttempt first(PostingJdAnalysis jd, PostingDocumentSubmission submission) {
        return first(jd, submission, null);
    }

    public static PostingAnalysisAttempt first(PostingJdAnalysis jd, PostingDocumentSubmission submission,
                                               OffsetDateTime deadlineAt) {
        var attempt = new PostingAnalysisAttempt(jd, submission, Stage.JD, jd.getEventId(), jd.getRequestedAt());
        attempt.deadlineAt = deadlineAt;
        return attempt;
    }

    public static PostingAnalysisAttempt first(PostingDocumentAnalysis document) {
        var attempt = new PostingAnalysisAttempt(document.getJdAnalysis(), document.getSubmission(),
                Stage.DOCUMENT, document.getEventId(), document.getRequestedAt());
        attempt.deadlineAt = document.getDeadlineAt();
        return attempt;
    }

    public static PostingAnalysisAttempt retry(PostingJdAnalysis jd, PostingDocumentSubmission submission,
                                               String eventId, OffsetDateTime requestedAt) {
        return retry(jd, submission, eventId, requestedAt, null);
    }

    public static PostingAnalysisAttempt retry(PostingJdAnalysis jd, PostingDocumentSubmission submission,
                                               String eventId, OffsetDateTime requestedAt, OffsetDateTime deadlineAt) {
        var attempt = new PostingAnalysisAttempt(jd, submission, Stage.JD, eventId, requestedAt);
        attempt.deadlineAt = deadlineAt;
        jd.reopenAfterFailure();
        return attempt;
    }

    public static PostingAnalysisAttempt retry(PostingDocumentAnalysis document, String eventId,
                                               OffsetDateTime requestedAt) {
        return retry(document, eventId, requestedAt, null);
    }

    public static PostingAnalysisAttempt retry(PostingDocumentAnalysis document, String eventId,
                                               OffsetDateTime requestedAt, OffsetDateTime deadlineAt) {
        var attempt = new PostingAnalysisAttempt(document.getJdAnalysis(), document.getSubmission(),
                Stage.DOCUMENT, eventId, requestedAt);
        attempt.deadlineAt = deadlineAt;
        document.reopenAfterFailure(deadlineAt);
        return attempt;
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

    public boolean isAcceptedSuccess() {
        return status == Status.SUCCEEDED && Boolean.TRUE.equals(accepted);
    }

    /** 확정 실패 시도의 원인 분류. 실패 상태가 아니면 빈 값이다. */
    public Optional<PostingAnalysisFailureCause> failureCause() {
        if (status != Status.FAILED) {
            return Optional.empty();
        }
        return Optional.of(PostingAnalysisFailureCause.fromErrorStage(errorStage));
    }

    /** 이 시도에 적용되는 유효 지연 기준 시각. 시도에 기록된 deadlineAt을 우선하고 없으면 requestedAt + 기준 시간을 쓴다. */
    public Optional<OffsetDateTime> effectiveDeadline(Duration stageThreshold) {
        if (deadlineAt != null) {
            return Optional.of(deadlineAt);
        }
        if (stageThreshold == null) {
            return Optional.empty();
        }
        return Optional.of(requestedAt.plus(stageThreshold));
    }

    /** 기준 시각(now)에서 이 시도의 응답 지연 상태를 판정한다. DELAYED는 실패 확정이 아니다. */
    public PostingAnalysisDelayStatus delayStatusAt(OffsetDateTime now, Duration stageThreshold) {
        Objects.requireNonNull(now, "now must not be null");
        if (status != Status.REQUESTED) {
            return PostingAnalysisDelayStatus.NOT_IN_PROGRESS;
        }
        return effectiveDeadline(stageThreshold)
                .filter(effective -> !now.isBefore(effective))
                .map(ignored -> PostingAnalysisDelayStatus.DELAYED)
                .orElse(PostingAnalysisDelayStatus.WITHIN_THRESHOLD);
    }

    public void finishJd(boolean firstSuccess) {
        if (stage != Stage.JD || jdAnalysis.getStatus() == PostingJdAnalysis.Status.REQUESTED) {
            throw new IllegalStateException("종료된 JD 분석이 필요합니다.");
        }
        finish(jdAnalysis.getStatus() == PostingJdAnalysis.Status.SUCCEEDED, firstSuccess,
                jdAnalysis.getFinishedAt(), jdAnalysis.getErrorStage(), jdAnalysis.getErrorCode());
    }

    public void finishDocument(PostingDocumentAnalysis document) {
        finishDocument(document, true);
    }

    public void finishDocument(PostingDocumentAnalysis document, boolean firstSuccess) {
        if (stage != Stage.DOCUMENT || document.isRequested()
                || !Objects.equals(postingId, document.getJobPosting().getJobPostingId())
                || jdVersion != document.getJdVersion() || submissionVersion != document.getSubmissionVersion()) {
            throw new IllegalStateException("같은 입력의 종료된 서류 분석이 필요합니다.");
        }
        finish(document.getStatus() == PostingDocumentAnalysisStatus.SUCCEEDED, firstSuccess,
                document.getFinishedAt(), document.getErrorStage(), document.getErrorCode());
        job = document.getJob();
        role = document.getRole();
        portfolioStatus = document.getPortfolioStatus();
        portfolioIssue = document.getPortfolioIssue();
    }

    /** 원문 컬럼 추가 전에 종료된 시도만 보완한다. 현재 입력의 종료 시각과 일치해야 한다. */
    public void restoreRejectedReply(PostingDocumentAnalysis document) {
        if (stage != Stage.DOCUMENT || status != Status.FAILED || !document.isRejectedOnAcceptance()
                || !Objects.equals(postingId, document.getJobPosting().getJobPostingId())
                || jdVersion != document.getJdVersion() || submissionVersion != document.getSubmissionVersion()
                || !finishedAt.isEqual(document.getFinishedAt())) {
            return;
        }
        if (job == null) {
            job = document.getJob();
        }
        if (role == null) {
            role = document.getRole();
        }
    }

    private void finish(boolean succeeded, boolean firstSuccess, OffsetDateTime at, String stage, String code) {
        if (status != Status.REQUESTED) {
            throw new IllegalStateException("이미 종료된 분석 시도입니다.");
        }
        status = succeeded ? Status.SUCCEEDED : Status.FAILED;
        accepted = succeeded && firstSuccess ? Boolean.TRUE : null;
        finishedAt = Objects.requireNonNull(at);
        errorStage = stage;
        errorCode = code;
    }
}
