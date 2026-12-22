package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Status;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingAnalysisEligibility.AcceptedJdSummary;
import com.weiver.jobposting.type.PostingAnalysisActionDecision;
import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 공고별 JD·서류 분석 시도 이력, 최초 성공 조회, 재시도 자격 판정, 발행 실패 보상 및 응답 지연 감지 서비스.
 *
 * <p>#268 공통 시도 이력을 기반으로 #207 실패 복구·지연 감지와 #265 분석하기 버튼·편집 제한의 단일 판정 지점을 제공한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(PostingAnalysisRecoveryProperties.class)
public class PostingAnalysisAttemptService {

    private static final int ERROR_CODE_MAX_LENGTH = 50;

    private final ApplicantJobPostingRepository postings;
    private final PostingAnalysisAttemptRepository attempts;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository documents;
    private final PostingDocumentSubmissionRepository submissions;
    private final PostingAnalysisRecoveryProperties recoveryProperties;
    private final PlatformTransactionManager transactionManager;

    /** 커밋 후 발행 실패 보상 처리 결과. */
    public enum PublishFailureResult {
        MARKED_FAILED,
        NOT_FOUND,
        ALREADY_FINISHED,
        STALE_ATTEMPT,
        ALREADY_ACCEPTED
    }

    /** 단계별 지연 기준을 초과한 진행 중 시도 스냅샷(자동 실패 확정하지 않고 대조 대상으로만 반환한다). */
    public record DelayedAttemptSnapshot(
            Long attemptId,
            Long postingId,
            Stage stage,
            int jdVersion,
            Integer submissionVersion,
            String eventId,
            OffsetDateTime requestedAt,
            OffsetDateTime effectiveDeadlineAt,
            Duration elapsed
    ) {
    }

    /** 시도 이력이 없는 기존 성공 건은 입력 행의 최초 요청 ID를 쓴다. */
    @Transactional(readOnly = true)
    public Optional<String> acceptedEventId(Long postingId, Stage stage) {
        return attempts.findAcceptedEventId(postingId, stage.name());
    }

    /** 최초 성공으로 인정된 JD 분석 요약(서류 분석 재사용·참조용). INSUFFICIENT도 JD 성공이다. */
    @Transactional(readOnly = true)
    public Optional<AcceptedJdSummary> acceptedJd(Long postingId) {
        return findAcceptedJd(postingId)
                .map(resolved -> new AcceptedJdSummary(
                        resolved.analysis().getJdAnalysisId(),
                        resolved.analysis().getJdVersion(),
                        resolved.eventId(),
                        resolved.analysis().getJdStatus()));
    }

    /**
     * 공고 행 잠금 안에서 분석 시작·재시도 자격, 기존 JD 재사용 정보, 응답 지연 및 편집 잠금 상태를 판정한다.
     *
     * <p>#265 분석하기 버튼과 편집 제한 검사에서 공통으로 호출한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostingAnalysisEligibility evaluateEligibility(ApplicantJobPosting lockedPosting) {
        return evaluateEligibility(lockedPosting, OffsetDateTime.now());
    }

    /** 기준 시각(now)으로 분석 시작·재시도 자격 및 지연·잠금 상태를 판정한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostingAnalysisEligibility evaluateEligibility(ApplicantJobPosting lockedPosting, OffsetDateTime now) {
        Objects.requireNonNull(lockedPosting, "lockedPosting must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Long postingId = lockedPosting.getJobPostingId();
        String postingPublicId = lockedPosting.getPublicId();

        ResolvedAcceptedJd acceptedJd = findAcceptedJd(postingId).orElse(null);
        if (acceptedJd == null) {
            return evaluateJdStage(lockedPosting, now);
        }

        AcceptedJdSummary jdSummary = new AcceptedJdSummary(
                acceptedJd.analysis().getJdAnalysisId(),
                acceptedJd.analysis().getJdVersion(),
                acceptedJd.eventId(),
                acceptedJd.analysis().getJdStatus());

        String acceptedDocumentEventId = acceptedEventId(postingId, Stage.DOCUMENT).orElse(null);
        if (acceptedDocumentEventId != null) {
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    PostingAnalysisActionDecision.BLOCKED_ALREADY_COMPLETED,
                    null,
                    true,
                    true,
                    jdSummary,
                    acceptedDocumentEventId,
                    null,
                    null,
                    null,
                    PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                    null,
                    null,
                    null);
        }
        return evaluateDocumentStage(lockedPosting, jdSummary, now);
    }

    /**
     * JD 단계의 새 시도(최초 시작, 수정 입력 재시도, 동일 입력 재시도)를 잠근 공고 트랜잭션 안에서 연다.
     *
     * <p>이미 JD 최초 성공이 있거나 진행 중인 시도가 있으면 빈 값을 반환한다.
     * 반환값이 있을 때만 호출자가 같은 봉투의 커밋 후 발행을 등록해야 한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> openJdAttempt(
            ApplicantJobPosting lockedPosting,
            PostingDocumentSubmission submission,
            String eventId,
            OffsetDateTime requestedAt) {
        Objects.requireNonNull(lockedPosting, "lockedPosting must not be null");
        validateNewEvent(eventId, requestedAt);
        Long postingId = lockedPosting.getJobPostingId();
        if (submission != null && !Objects.equals(postingId, submission.getJobPosting().getJobPostingId())) {
            throw new IllegalArgumentException("공고가 다른 제출본입니다.");
        }
        PostingDocumentSubmission managedSubmission = resolveManagedSubmission(submission);
        if (acceptedEventId(postingId, Stage.JD).isPresent() || hasActiveCurrentAttempt(lockedPosting, Stage.JD)) {
            return Optional.empty();
        }
        ensureUnusedEventId(eventId);

        OffsetDateTime deadlineAt = recoveryProperties.computeDeadline(Stage.JD, requestedAt).orElse(null);
        PostingJdAnalysis existing = jdAnalyses
                .findByPosting_JobPostingIdAndJdVersion(postingId, lockedPosting.getJdVersion())
                .orElse(null);
        if (existing == null) {
            PostingJdAnalysis created = jdAnalyses.saveAndFlush(
                    new PostingJdAnalysis(lockedPosting, lockedPosting.getJdVersion(), eventId, requestedAt));
            return Optional.of(attempts.saveAndFlush(
                    PostingAnalysisAttempt.first(created, managedSubmission, deadlineAt)));
        }
        if (!existing.isFailed()) {
            return Optional.empty();
        }
        backfillLegacyJdFailure(existing);
        return Optional.of(attempts.saveAndFlush(
                PostingAnalysisAttempt.retry(existing, managedSubmission, eventId, requestedAt, deadlineAt)));
    }

    /**
     * 서류 단계의 새 시도(JD 성공 후 최초 시작, 서류 보완 재시도, 동일 입력 재시도)를 잠근 공고 트랜잭션 안에서 연다.
     *
     * <p>현재 버전의 성공 JD 결과를 재사용한다. JD 성공이 없거나, 서류 최초 성공이 이미 있거나, 진행 중인 서류 시도가
     * 있으면 빈 값을 반환한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> openDocumentAttempt(
            ApplicantJobPosting lockedPosting,
            PostingDocumentSubmission submission,
            String eventId,
            OffsetDateTime requestedAt) {
        Objects.requireNonNull(lockedPosting, "lockedPosting must not be null");
        Objects.requireNonNull(submission, "submission must not be null");
        validateNewEvent(eventId, requestedAt);
        Long postingId = lockedPosting.getJobPostingId();
        if (!Objects.equals(postingId, submission.getJobPosting().getJobPostingId())) {
            throw new IllegalArgumentException("공고가 다른 제출본입니다.");
        }
        PostingDocumentSubmission managedSubmission = resolveManagedSubmission(submission);
        // 과거 다중 성공 공고도 최초 인정 이력은 유지하고 서류에는 현재 버전의 성공 결과를 연결한다.
        var currentJd = jdAnalyses.findCurrent(postingId, lockedPosting.getJdVersion()).orElse(null);
        if (currentJd == null) {
            return Optional.empty();
        }
        if (acceptedEventId(postingId, Stage.DOCUMENT).isPresent()
                || hasActiveCurrentAttempt(lockedPosting, Stage.DOCUMENT)) {
            return Optional.empty();
        }
        ensureUnusedEventId(eventId);

        OffsetDateTime deadlineAt = recoveryProperties.computeDeadline(Stage.DOCUMENT, requestedAt).orElse(null);
        PostingDocumentAnalysis existing = documents
                .findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        postingId, currentJd.getJdVersion(), managedSubmission.getSubmissionVersion())
                .orElse(null);
        if (existing == null) {
            PostingDocumentAnalysis created = documents.saveAndFlush(PostingDocumentAnalysis.request(
                    managedSubmission, currentJd, eventId, requestedAt, deadlineAt));
            return Optional.of(attempts.saveAndFlush(PostingAnalysisAttempt.first(created)));
        }
        if (!existing.isFailed()) {
            return Optional.empty();
        }
        backfillLegacyDocumentFailure(postingId, existing);
        return Optional.of(attempts.saveAndFlush(
                PostingAnalysisAttempt.retry(existing, eventId, requestedAt, deadlineAt)));
    }

    /** 실패가 확정된 현행 입력만 다시 연다. 호출자는 같은 트랜잭션에서 반환된 요청의 커밋 후 발행을 등록한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> retryFailed(String postingPublicId, Long applicantId, Stage stage,
                                                        String eventId, OffsetDateTime requestedAt) {
        Objects.requireNonNull(stage, "stage must not be null");
        validateNewEvent(eventId, requestedAt);
        var posting = postings.findForAnalysisUpdate(postingPublicId, applicantId).orElse(null);
        if (posting == null || acceptedEventId(posting.getJobPostingId(), stage).isPresent()
                || hasActiveCurrentAttempt(posting, stage)) {
            return Optional.empty();
        }
        ensureUnusedEventId(eventId);
        return switch (stage) {
            case JD -> retryJd(posting, eventId, requestedAt);
            case DOCUMENT -> retryDocument(posting, eventId, requestedAt);
        };
    }

    /**
     * 커밋 후 RabbitMQ 발행에서 미전달이 확정된 경우(동기 전송 예외, 라우팅 반환 또는 명시적 NACK) 새 트랜잭션에서 해당 시도만
     * 실패(EVENT_PUBLISH)로 전환해 무한 잠금을 방지하고 사용자 재시도를 허용한다.
     *
     * <p>publisher confirm timeout처럼 전달 여부가 불명확한 경우에는 호출하지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublishFailureResult markPublishFailed(String eventId, String errorCode) {
        return markPublishFailed(eventId, errorCode, OffsetDateTime.now());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublishFailureResult markPublishFailed(String eventId, String errorCode, OffsetDateTime failedAt) {
        Objects.requireNonNull(failedAt, "failedAt must not be null");
        if (!StringUtils.hasText(eventId)) {
            return PublishFailureResult.NOT_FOUND;
        }
        // 잠금 대기 전에 엔티티를 1차 캐시에 올리지 않도록 공고 PK만 먼저 조회한다.
        Long postingId = attempts.findPostingIdByEventId(eventId).orElse(null);
        if (postingId == null) {
            return PublishFailureResult.NOT_FOUND;
        }
        ApplicantJobPosting lockedPosting = postings.findByIdForUpdate(postingId).orElse(null);
        if (lockedPosting == null) {
            return PublishFailureResult.NOT_FOUND;
        }
        PostingAnalysisAttempt attempt = attempts.findByEventId(eventId).orElse(null);
        if (attempt == null) {
            return PublishFailureResult.NOT_FOUND;
        }
        if (!attempt.isRequested()) {
            return PublishFailureResult.ALREADY_FINISHED;
        }
        PostingAnalysisAttempt latest = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(attempt.getPostingId(), attempt.getStage())
                .orElse(null);
        if (latest != null && !latest.getEventId().equals(attempt.getEventId())) {
            return PublishFailureResult.STALE_ATTEMPT;
        }
        if (acceptedEventId(attempt.getPostingId(), attempt.getStage()).isPresent()) {
            return PublishFailureResult.ALREADY_ACCEPTED;
        }

        String normalizedCode = normalizeErrorCode(errorCode, PostingAnalysisAttempt.BROKER_SEND_FAILED_CODE);
        if (attempt.getStage() == Stage.JD) {
            PostingJdAnalysis jd = jdAnalyses
                    .findByPosting_JobPostingIdAndJdVersion(attempt.getPostingId(), attempt.getJdVersion())
                    .orElse(null);
            if (jd == null || !jd.isRequested()) {
                return PublishFailureResult.ALREADY_FINISHED;
            }
            jd.fail(PostingAnalysisAttempt.EVENT_PUBLISH_STAGE, normalizedCode, failedAt);
            attempt.finishJd(false);
        } else {
            PostingDocumentAnalysis document = documents
                    .findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                            attempt.getPostingId(), attempt.getJdVersion(), attempt.getSubmissionVersion())
                    .orElse(null);
            if (document == null || !document.isRequested()) {
                return PublishFailureResult.ALREADY_FINISHED;
            }
            document.markFailed(PostingAnalysisAttempt.EVENT_PUBLISH_STAGE, normalizedCode, null, null, failedAt);
            attempt.finishDocument(document, false);
        }
        log.warn("공고 분석 요청 발행 실패를 확정 실패로 전환했다. postingId={}, stage={}, eventId={}, errorCode={}",
                attempt.getPostingId(), attempt.getStage(), eventId, normalizedCode);
        return PublishFailureResult.MARKED_FAILED;
    }

    /** 시도 테이블 도입 전 요청도 일반 완료 처리와 같은 조건으로 원 ID와 시각을 복원한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> restoreMissingAttempt(String eventId) {
        List<Long> ids = attempts.findInputPostingIds(eventId);
        if (ids.size() != 1) {
            return Optional.empty();
        }
        Long id = ids.getFirst();
        var posting = postings.findByIdForUpdate(id).orElse(null);
        if (posting == null || posting.getApplicant().isDeleted()) {
            return Optional.empty();
        }
        var existing = attempts.findPostingIdByEventId(eventId);
        if (existing.isPresent()) {
            return existing.filter(id::equals);
        }

        int version = posting.getJdVersion();
        var jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(id, version).orElse(null);
        if (jd != null && jd.isRequested() && eventId.equals(jd.getEventId())) {
            if (attempts.existsByPostingIdAndStageAndJdVersion(id, Stage.JD, version)
                    || acceptedEventId(id, Stage.JD).isPresent()) {
                return Optional.empty();
            }
            attempts.saveAndFlush(PostingAnalysisAttempt.first(jd, null));
        } else {
            var document = documents.findByEventId(eventId).orElse(null);
            if (document == null || !document.isRequested() || !matchesCurrentDocumentInput(posting, document)
                    || attempts.existsByPostingIdAndStageAndJdVersionAndSubmissionVersion(
                            id, Stage.DOCUMENT, version, document.getSubmissionVersion())
                    || acceptedEventId(id, Stage.DOCUMENT).isPresent()) {
                return Optional.empty();
            }
            attempts.saveAndFlush(PostingAnalysisAttempt.first(document));
        }
        return Optional.of(id);
    }

    /**
     * 단계별 지연 기준을 초과한 진행 중(REQUESTED) 시도를 조회한다.
     *
     * <p>누락된 이력만 복원하며 자동으로 실패 확정·잠금 해제·재발행하지 않는다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<DelayedAttemptSnapshot> findDelayedAttempts(Stage stage, OffsetDateTime now) {
        Objects.requireNonNull(stage, "stage must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Duration threshold = recoveryProperties.delayThreshold(stage).orElse(null);
        OffsetDateTime cutoff = threshold == null ? null : now.minus(threshold);
        var read = new TransactionTemplate(transactionManager);
        read.setReadOnly(true);
        var write = new TransactionTemplate(transactionManager);

        List<String> missing = read.execute(status -> {
            if (stage == Stage.DOCUMENT) {
                return attempts.findMissingDocumentEvents(now, cutoff);
            }
            return cutoff == null ? List.of() : attempts.findMissingJdEvents(cutoff);
        });
        // 다음 공고의 잠금을 기다리기 전에 이전 공고의 복원을 커밋하고 잠금을 해제한다.
        for (String eventId : missing) {
            write.executeWithoutResult(status -> restoreMissingAttempt(eventId));
        }
        return read.execute(status -> loadDelayedAttempts(stage, now, threshold, cutoff));
    }

    private List<DelayedAttemptSnapshot> loadDelayedAttempts(
            Stage stage, OffsetDateTime now, Duration threshold, OffsetDateTime cutoff) {
        List<PostingAnalysisAttempt> delayed = threshold == null
                ? attempts.findDelayedWithExplicitDeadline(stage, now)
                : attempts.findDelayedByDeadlineOrRequestedAt(stage, now, cutoff);

        return delayed.stream()
                .filter(attempt -> acceptedEventId(attempt.getPostingId(), stage).isEmpty())
                .filter(attempt -> isLatestAndCurrentVersion(attempt))
                .map(attempt -> new DelayedAttemptSnapshot(
                        attempt.getAttemptId(),
                        attempt.getPostingId(),
                        attempt.getStage(),
                        attempt.getJdVersion(),
                        attempt.getSubmissionVersion(),
                        attempt.getEventId(),
                        attempt.getRequestedAt(),
                        attempt.effectiveDeadline(threshold).orElse(null),
                        Duration.between(attempt.getRequestedAt(), now)))
                .toList();
    }

    private PostingAnalysisEligibility evaluateJdStage(ApplicantJobPosting posting, OffsetDateTime now) {
        Long postingId = posting.getJobPostingId();
        String postingPublicId = posting.getPublicId();
        Duration threshold = recoveryProperties.delayThreshold(Stage.JD).orElse(null);
        PostingAnalysisAttempt activeAttempt = findActiveCurrentAttempt(posting, Stage.JD).orElse(null);
        if (activeAttempt != null) {
            PostingAnalysisDelayStatus delayStatus = activeAttempt.delayStatusAt(now, threshold);
            PostingAnalysisActionDecision decision = delayStatus == PostingAnalysisDelayStatus.DELAYED
                    ? PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED
                    : PostingAnalysisActionDecision.BLOCKED_IN_PROGRESS;
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    decision,
                    Stage.JD,
                    true,
                    true,
                    null,
                    null,
                    activeAttempt.getEventId(),
                    activeAttempt.getRequestedAt(),
                    activeAttempt.effectiveDeadline(threshold).orElse(null),
                    delayStatus,
                    null,
                    null,
                    null);
        }

        PostingAnalysisAttempt latestAttempt = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, Stage.JD)
                .orElse(null);
        if (latestAttempt != null) {
            if (latestAttempt.isFailed()) {
                return new PostingAnalysisEligibility(
                        postingPublicId,
                        PostingAnalysisActionDecision.RETRY_JD,
                        Stage.JD,
                        false,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                        latestAttempt.failureCause().orElse(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE),
                        latestAttempt.getErrorStage(),
                        latestAttempt.getErrorCode());
            }
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    PostingAnalysisActionDecision.START_JD,
                    Stage.JD,
                    false,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                    null,
                    null,
                    null);
        }

        PostingJdAnalysis legacyJd = jdAnalyses
                .findFirstByPosting_JobPostingIdOrderByJdAnalysisIdDesc(postingId)
                .orElse(null);
        if (legacyJd == null || (legacyJd.isRequested() && legacyJd.getJdVersion() != posting.getJdVersion())) {
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    PostingAnalysisActionDecision.START_JD,
                    Stage.JD,
                    false,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                    null,
                    null,
                    null);
        }
        if (legacyJd.isRequested()) {
            OffsetDateTime effectiveDeadline = threshold == null ? null : legacyJd.getRequestedAt().plus(threshold);
            PostingAnalysisDelayStatus delayStatus = legacyDelayStatus(effectiveDeadline, now);
            PostingAnalysisActionDecision decision = delayStatus == PostingAnalysisDelayStatus.DELAYED
                    ? PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED
                    : PostingAnalysisActionDecision.BLOCKED_IN_PROGRESS;
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    decision,
                    Stage.JD,
                    true,
                    true,
                    null,
                    null,
                    legacyJd.getEventId(),
                    legacyJd.getRequestedAt(),
                    effectiveDeadline,
                    delayStatus,
                    null,
                    null,
                    null);
        }
        return new PostingAnalysisEligibility(
                postingPublicId,
                PostingAnalysisActionDecision.RETRY_JD,
                Stage.JD,
                false,
                false,
                null,
                null,
                null,
                null,
                null,
                PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                PostingAnalysisFailureCause.fromErrorStage(legacyJd.getErrorStage()),
                legacyJd.getErrorStage(),
                legacyJd.getErrorCode());
    }

    private PostingAnalysisEligibility evaluateDocumentStage(
            ApplicantJobPosting posting, AcceptedJdSummary jdSummary, OffsetDateTime now) {
        Long postingId = posting.getJobPostingId();
        String postingPublicId = posting.getPublicId();
        Duration threshold = recoveryProperties.delayThreshold(Stage.DOCUMENT).orElse(null);
        PostingAnalysisAttempt activeAttempt = findActiveCurrentAttempt(posting, Stage.DOCUMENT).orElse(null);
        if (activeAttempt != null) {
            PostingAnalysisDelayStatus delayStatus = activeAttempt.delayStatusAt(now, threshold);
            PostingAnalysisActionDecision decision = delayStatus == PostingAnalysisDelayStatus.DELAYED
                    ? PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED
                    : PostingAnalysisActionDecision.BLOCKED_IN_PROGRESS;
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    decision,
                    Stage.DOCUMENT,
                    true,
                    true,
                    jdSummary,
                    null,
                    activeAttempt.getEventId(),
                    activeAttempt.getRequestedAt(),
                    activeAttempt.effectiveDeadline(threshold).orElse(null),
                    delayStatus,
                    null,
                    null,
                    null);
        }

        PostingAnalysisAttempt latestAttempt = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, Stage.DOCUMENT)
                .orElse(null);
        if (latestAttempt != null) {
            if (latestAttempt.isFailed()) {
                return new PostingAnalysisEligibility(
                        postingPublicId,
                        PostingAnalysisActionDecision.RETRY_DOCUMENT,
                        Stage.DOCUMENT,
                        true,
                        false,
                        jdSummary,
                        null,
                        null,
                        null,
                        null,
                        PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                        latestAttempt.failureCause().orElse(PostingAnalysisFailureCause.AI_EXPLICIT_FAILURE),
                        latestAttempt.getErrorStage(),
                        latestAttempt.getErrorCode());
            }
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    PostingAnalysisActionDecision.START_DOCUMENT,
                    Stage.DOCUMENT,
                    true,
                    false,
                    jdSummary,
                    null,
                    null,
                    null,
                    null,
                    PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                    null,
                    null,
                    null);
        }

        PostingDocumentAnalysis legacyDocument = documents
                .findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(postingId)
                .orElse(null);
        if (legacyDocument == null || (legacyDocument.isRequested() && !matchesCurrentDocumentInput(posting, legacyDocument))) {
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    PostingAnalysisActionDecision.START_DOCUMENT,
                    Stage.DOCUMENT,
                    true,
                    false,
                    jdSummary,
                    null,
                    null,
                    null,
                    null,
                    PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                    null,
                    null,
                    null);
        }
        if (legacyDocument.isRequested()) {
            OffsetDateTime effectiveDeadline = legacyDocument.getDeadlineAt() != null
                    ? legacyDocument.getDeadlineAt()
                    : (threshold == null ? null : legacyDocument.getRequestedAt().plus(threshold));
            PostingAnalysisDelayStatus delayStatus = legacyDelayStatus(effectiveDeadline, now);
            PostingAnalysisActionDecision decision = delayStatus == PostingAnalysisDelayStatus.DELAYED
                    ? PostingAnalysisActionDecision.BLOCKED_RESPONSE_DELAYED
                    : PostingAnalysisActionDecision.BLOCKED_IN_PROGRESS;
            return new PostingAnalysisEligibility(
                    postingPublicId,
                    decision,
                    Stage.DOCUMENT,
                    true,
                    true,
                    jdSummary,
                    null,
                    legacyDocument.getEventId(),
                    legacyDocument.getRequestedAt(),
                    effectiveDeadline,
                    delayStatus,
                    null,
                    null,
                    null);
        }
        return new PostingAnalysisEligibility(
                postingPublicId,
                PostingAnalysisActionDecision.RETRY_DOCUMENT,
                Stage.DOCUMENT,
                true,
                false,
                jdSummary,
                null,
                null,
                null,
                null,
                PostingAnalysisDelayStatus.NOT_IN_PROGRESS,
                PostingAnalysisFailureCause.fromErrorStage(legacyDocument.getErrorStage()),
                legacyDocument.getErrorStage(),
                legacyDocument.getErrorCode());
    }

    private Optional<PostingAnalysisAttempt> retryJd(ApplicantJobPosting posting, String eventId, OffsetDateTime at) {
        var id = posting.getJobPostingId();
        var jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(id, posting.getJdVersion()).orElse(null);
        if (jd == null || jd.getStatus() != PostingJdAnalysis.Status.FAILED) {
            return Optional.empty();
        }
        backfillLegacyJdFailure(jd);
        var submission = submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(id).orElse(null);
        OffsetDateTime deadlineAt = recoveryProperties.computeDeadline(Stage.JD, at).orElse(null);
        return Optional.of(attempts.saveAndFlush(PostingAnalysisAttempt.retry(jd, submission, eventId, at, deadlineAt)));
    }

    private Optional<PostingAnalysisAttempt> retryDocument(ApplicantJobPosting posting, String eventId, OffsetDateTime at) {
        var id = posting.getJobPostingId();
        if (acceptedEventId(id, Stage.JD).isEmpty()) {
            return Optional.empty();
        }
        var document = submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(id)
                .flatMap(s -> documents.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        id, posting.getJdVersion(), s.getSubmissionVersion())).orElse(null);
        if (document == null || document.getStatus() != PostingDocumentAnalysisStatus.FAILED) {
            return Optional.empty();
        }
        backfillLegacyDocumentFailure(id, document);
        OffsetDateTime deadlineAt = recoveryProperties.computeDeadline(Stage.DOCUMENT, at).orElse(null);
        return Optional.of(attempts.saveAndFlush(PostingAnalysisAttempt.retry(document, eventId, at, deadlineAt)));
    }

    private void backfillLegacyJdFailure(PostingJdAnalysis jd) {
        if (attempts.findByEventId(jd.getEventId()).isEmpty()) {
            var original = PostingAnalysisAttempt.first(jd, null);
            original.finishJd(false);
            attempts.save(original);
        }
    }

    private void backfillLegacyDocumentFailure(Long postingId, PostingDocumentAnalysis document) {
        if (attempts.findByEventId(document.getEventId()).isEmpty()) {
            var original = PostingAnalysisAttempt.first(document);
            original.finishDocument(document);
            attempts.save(original);
        } else if (document.isRejectedOnAcceptance()) {
            attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, Stage.DOCUMENT)
                    .ifPresent(previous -> previous.restoreRejectedReply(document));
        }
    }

    private Optional<ResolvedAcceptedJd> findAcceptedJd(Long postingId) {
        Optional<PostingAnalysisAttempt> acceptedAttempt =
                attempts.findByPostingIdAndStageAndAcceptedTrue(postingId, Stage.JD);
        if (acceptedAttempt.isPresent()) {
            PostingAnalysisAttempt attempt = acceptedAttempt.get();
            return Optional.of(new ResolvedAcceptedJd(attempt.getJdAnalysis(), attempt.getEventId()));
        }
        return attempts.findAcceptedEventId(postingId, Stage.JD.name())
                .flatMap(eventId -> jdAnalyses.findByEventId(eventId)
                        .map(jd -> new ResolvedAcceptedJd(jd, eventId)));
    }

    private boolean hasActiveCurrentAttempt(ApplicantJobPosting posting, Stage stage) {
        return findActiveCurrentAttempt(posting, stage).isPresent();
    }

    /**
     * 결과 수신(#260)·편집 잠금(#265)과 동일한 기준(최신 시도 및 현재 입력 버전 일치)으로 진행 중 시도를 찾는다.
     * 과거 버전에 남아 회신이 무시되는 레거시 REQUESTED 행으로 인해 영구 잠금·재시도 차단이 생기지 않게 한다.
     */
    private Optional<PostingAnalysisAttempt> findActiveCurrentAttempt(ApplicantJobPosting posting, Stage stage) {
        Long postingId = posting.getJobPostingId();
        PostingAnalysisAttempt latest = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, stage)
                .orElse(null);
        if (latest == null || !latest.isRequested()) {
            return Optional.empty();
        }
        return matchesCurrentInput(posting, latest) ? Optional.of(latest) : Optional.empty();
    }

    private boolean isLatestAndCurrentVersion(PostingAnalysisAttempt attempt) {
        PostingAnalysisAttempt latest = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(attempt.getPostingId(), attempt.getStage())
                .orElse(null);
        if (latest == null || !latest.getEventId().equals(attempt.getEventId())) {
            return false;
        }
        ApplicantJobPosting posting = postings.findById(attempt.getPostingId()).orElse(null);
        return posting != null && matchesCurrentInput(posting, attempt);
    }

    private boolean matchesCurrentInput(ApplicantJobPosting posting, PostingAnalysisAttempt attempt) {
        if (attempt.getJdVersion() != posting.getJdVersion()) {
            return false;
        }
        if (attempt.getStage() == Stage.JD) {
            return true;
        }
        return matchesLatestSubmission(posting.getJobPostingId(), attempt.getSubmissionVersion());
    }

    private boolean matchesCurrentDocumentInput(ApplicantJobPosting posting, PostingDocumentAnalysis document) {
        return document.getJdVersion() == posting.getJdVersion()
                && matchesLatestSubmission(posting.getJobPostingId(), document.getSubmissionVersion());
    }

    private boolean matchesLatestSubmission(Long postingId, Integer submissionVersion) {
        Integer latestSubmissionVersion = submissions
                .findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(postingId)
                .map(PostingDocumentSubmission::getSubmissionVersion)
                .orElse(null);
        return latestSubmissionVersion != null && Objects.equals(submissionVersion, latestSubmissionVersion);
    }

    private PostingDocumentSubmission resolveManagedSubmission(PostingDocumentSubmission submission) {
        if (submission == null || submission.getSubmissionId() == null) {
            return submission;
        }
        return submissions.findById(submission.getSubmissionId()).orElse(submission);
    }

    private void validateNewEvent(String eventId, OffsetDateTime requestedAt) {
        if (!StringUtils.hasText(eventId)) {
            throw new IllegalArgumentException("eventId는 비어 있을 수 없습니다.");
        }
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
    }

    private void ensureUnusedEventId(String eventId) {
        // 이력이 없는 기존 입력의 회신도 원래 요청에 도착해야 한다.
        if (attempts.existsInputEventId(eventId)) {
            throw new DataIntegrityViolationException("이미 분석 입력에 사용된 요청 ID입니다.");
        }
    }

    private static PostingAnalysisDelayStatus legacyDelayStatus(OffsetDateTime effectiveDeadline, OffsetDateTime now) {
        if (effectiveDeadline != null && !now.isBefore(effectiveDeadline)) {
            return PostingAnalysisDelayStatus.DELAYED;
        }
        return PostingAnalysisDelayStatus.WITHIN_THRESHOLD;
    }

    private static String normalizeErrorCode(String errorCode, String fallback) {
        if (!StringUtils.hasText(errorCode)) {
            return fallback;
        }
        String trimmed = errorCode.trim();
        return trimmed.length() <= ERROR_CODE_MAX_LENGTH ? trimmed : trimmed.substring(0, ERROR_CODE_MAX_LENGTH);
    }

    private record ResolvedAcceptedJd(PostingJdAnalysis analysis, String eventId) {
    }
}
