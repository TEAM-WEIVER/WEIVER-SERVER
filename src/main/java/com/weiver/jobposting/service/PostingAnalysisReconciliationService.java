package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData.LookupStatus;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckRequestedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService.ApplyOutcome;
import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 응답 지연 분석 시도의 AI 결과 대조 및 안전 복구 서비스(#207).
 *
 * <p>시간 초과만으로 분석 실패를 확정하거나 잠금을 풀지 않는다.
 * <ol>
 *   <li>Phase 1 (기존 이력 누락 시에만 공고 잠금): 지연 여부를 확인하고 원 요청 event_id 기반 대조 요청을 만든다.</li>
 *   <li>Phase 2 (트랜잭션·잠금 밖): {@link PostingAnalysisStatusLookupClient}로 AI 처리 상태와 결과를 대조한다.</li>
 *   <li>Phase 3 (쓰기 트랜잭션, 공고 행 잠금): 완료 회신과의 경합을 재확인한 뒤 기존 성공 재사용·진행 유지·확정 실패만 반영한다.</li>
 * </ol>
 *
 * <p>대조 자체가 실패하거나 무응답이면 상태를 임의로 실패로 바꾸거나 잠금을 풀지 않고 보류한다.
 * 운영 확인으로 요청 유실이 확정된 경우에만 {@link #failConfirmedLostAttempt}로 제한적으로 복구한다.
 */
@Slf4j
@Service
@EnableConfigurationProperties(PostingAnalysisRecoveryProperties.class)
public class PostingAnalysisReconciliationService {

    private static final int ERROR_FIELD_MAX = 50;
    private static final int JOB_ROLE_MAX = 50;
    private static final int PORTFOLIO_STATUS_MAX = 30;
    private static final int PORTFOLIO_ISSUE_MAX = 50;
    private static final Set<String> PORTFOLIO_STATUSES = Set.of("pdf", "none", "unavailable");

    private final ApplicantJobPostingRepository postings;
    private final PostingAnalysisAttemptRepository attempts;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository documentAnalyses;
    private final PostingDocumentSubmissionRepository submissions;
    private final PostingJdAnalysisService jdAnalysisService;
    private final PostingDocumentAnalysisResultService documentResultService;
    private final PostingAnalysisAttemptService attemptService;
    private final PostingAnalysisStatusLookupClient lookupClient;
    private final PostingAnalysisRecoveryProperties recoveryProperties;
    private final TransactionTemplate writeTx;

    public PostingAnalysisReconciliationService(
            ApplicantJobPostingRepository postings,
            PostingAnalysisAttemptRepository attempts,
            PostingJdAnalysisRepository jdAnalyses,
            PostingDocumentAnalysisRepository documentAnalyses,
            PostingDocumentSubmissionRepository submissions,
            PostingJdAnalysisService jdAnalysisService,
            PostingDocumentAnalysisResultService documentResultService,
            PostingAnalysisAttemptService attemptService,
            PostingAnalysisStatusLookupClient lookupClient,
            PostingAnalysisRecoveryProperties recoveryProperties,
            PlatformTransactionManager transactionManager) {
        this.postings = postings;
        this.attempts = attempts;
        this.jdAnalyses = jdAnalyses;
        this.documentAnalyses = documentAnalyses;
        this.submissions = submissions;
        this.jdAnalysisService = jdAnalysisService;
        this.documentResultService = documentResultService;
        this.attemptService = attemptService;
        this.lookupClient = lookupClient;
        this.recoveryProperties = recoveryProperties;
        this.writeTx = new TransactionTemplate(transactionManager);
    }

    public enum ReconciliationOutcome {
        /** AI에 저장된 기존 성공 결과를 재분석 없이 반영해 최초 성공으로 확정했다. */
        REUSED_AI_SUCCESS,
        /** AI가 성공 결과를 회신했으나 서버 수락 기준(공고 내용·PDF·직군/직무) 미충족으로 실패 처리했다. */
        REJECTED_AI_SUCCESS_AS_FAILED,
        /** AI에서 여전히 처리 중이어서 REQUESTED 상태와 잠금을 유지한다. */
        STILL_IN_PROGRESS,
        /** AI에서 실패가 확정돼 FAILED로 전환하고 사용자 재시도를 허용했다. */
        CONFIRMED_FAILED,
        /** 정책 설정에 따라 AI 미수신(NOT_FOUND)을 실패로 확정하고 사용자 재시도를 허용했다. */
        CONFIRMED_NOT_FOUND_FAILED,
        /** AI가 NOT_FOUND를 반환했으나 큐 잔류 가능성으로 실패 확정을 보류하고 REQUESTED를 유지한다. */
        NOT_FOUND_DEFERRED,
        /** 대조 호출 자체가 실패·무응답·형식 오류여서 REQUESTED와 잠금을 유지하고 복구를 보류한다. */
        LOOKUP_FAILED_DEFERRED,
        /** 운영 확인으로 유실이 확정된 지연 시도를 FAILED로 전환했다. */
        CONFIRMED_LOST_FAILED,
        /** 대조 대상 시도를 찾지 못했다. */
        SKIPPED_NOT_FOUND,
        /** 아직 단계별 지연 기준을 초과하지 않아 대조를 생략했다. */
        SKIPPED_NOT_DELAYED,
        /** 대조 전 또는 대조 중 실제 완료 회신 등으로 이미 종료돼 반영하지 않았다. */
        ALREADY_RESOLVED,
        /** 더 새로운 시도가 존재해 과거 시도를 건드리지 않았다. */
        STALE_ATTEMPT,
        /** 해당 단계에 이미 인정된 최초 성공이 있어 불변성을 유지했다. */
        ALREADY_ACCEPTED
    }

    public record ReconciliationResult(
            ReconciliationOutcome outcome,
            String eventId,
            Stage stage,
            String detail
    ) {
    }

    /**
     * 지연 기준을 초과한 단일 시도를 원 요청 event_id 기준으로 AI와 대조하고 안전하게 반영한다.
     * 외부 대조 호출(Phase 2) 동안에는 DB 트랜잭션과 공고 행 잠금을 잡지 않는다.
     */
    public ReconciliationResult reconcileDelayedAttempt(String eventId, OffsetDateTime now) {
        Objects.requireNonNull(now, "now must not be null");
        if (!StringUtils.hasText(eventId)) {
            return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "BLANK_EVENT_ID");
        }

        // Phase 1: 누락된 이력을 복원하고 지연 여부와 대조 요청 스냅샷을 준비한다.
        PreparedCheck prepared = writeTx.execute(status -> prepareCheck(eventId, now));
        if (prepared.earlyResult() != null) {
            return prepared.earlyResult();
        }

        // Phase 2: 트랜잭션·잠금 밖에서 AI 상태/결과를 대조한다.
        PostingAnalysisStatusCheckRequestedData request = prepared.request();
        PostingAnalysisStatusCheckCompletedData response;
        try {
            response = lookupClient.lookup(request);
            if (response == null) {
                response = PostingAnalysisStatusCheckCompletedData.unavailable(
                        request.originalEventId(), request.stage(), "NULL_LOOKUP_RESPONSE");
            }
        } catch (RuntimeException ex) {
            log.warn("공고 분석 지연 대조 호출 실패. eventId={}, stage={}, exception={}",
                    request.originalEventId(), request.stage(), ex.getClass().getSimpleName());
            response = PostingAnalysisStatusCheckCompletedData.unavailable(
                    request.originalEventId(), request.stage(), ex.getClass().getSimpleName());
        }

        if (!request.originalEventId().equals(response.originalEventId())
                || !request.stage().equals(response.stage())) {
            return new ReconciliationResult(ReconciliationOutcome.LOOKUP_FAILED_DEFERRED,
                    eventId, Stage.valueOf(request.stage()), "LOOKUP_IDENTITY_MISMATCH");
        }

        // Phase 3: 공고 행 잠금 안에서 경합을 재확인한 뒤 반영한다.
        return applyReconciledResponse(response, now);
    }

    /**
     * 대조 회신(동기 대조 또는 향후 비동기 대조 이벤트 회신)을 공고 행 잠금 안에서 반영한다.
     */
    public ReconciliationResult applyReconciledResponse(
            PostingAnalysisStatusCheckCompletedData response, OffsetDateTime now) {
        Objects.requireNonNull(response, "response must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (!StringUtils.hasText(response.originalEventId())) {
            return new ReconciliationResult(
                    ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, null, null, "MISSING_ORIGINAL_EVENT_ID");
        }
        return writeTx.execute(status -> applyUnderLock(response, now));
    }

    /**
     * 대조 자체가 불가하거나 장기 무응답일 때, 운영/외부 확인으로 요청 유실이 확정된 지연 시도만 제한적으로 실패 전환한다.
     *
     * <p>지연 기준을 초과하지 않았거나 이미 종료·성공한 시도는 변경하지 않는다.
     */
    public ReconciliationResult failConfirmedLostAttempt(String eventId, String reasonCode, OffsetDateTime now) {
        Objects.requireNonNull(now, "now must not be null");
        if (!StringUtils.hasText(eventId)) {
            return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "BLANK_EVENT_ID");
        }
        return writeTx.execute(status -> {
            // 잠금 대기 전에 엔티티를 1차 캐시에 올리지 않도록 공고 PK만 먼저 조회한다.
            Long postingId = resolvePostingId(eventId);
            if (postingId == null) {
                return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "ATTEMPT_NOT_FOUND");
            }
            ApplicantJobPosting lockedPosting = postings.findByIdForUpdate(postingId).orElse(null);
            if (lockedPosting == null || lockedPosting.getApplicant().isDeleted()) {
                return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "POSTING_NOT_FOUND");
            }
            PostingAnalysisAttempt attempt = attempts.findByEventId(eventId).orElse(null);
            if (attempt == null) {
                return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "ATTEMPT_NOT_FOUND");
            }
            ReconciliationResult guard = guardActiveCurrentAttempt(lockedPosting, attempt);
            if (guard != null) {
                return guard;
            }
            Duration threshold = recoveryProperties.delayThreshold(attempt.getStage()).orElse(null);
            if (attempt.delayStatusAt(now, threshold) != PostingAnalysisDelayStatus.DELAYED) {
                return new ReconciliationResult(
                        ReconciliationOutcome.SKIPPED_NOT_DELAYED, eventId, attempt.getStage(), "NOT_DELAYED");
            }
            String normalizedCode = normalizeErrorCode(reasonCode, PostingAnalysisAttempt.CONFIRMED_LOST_CODE);
            if (!markReconciliationMissing(attempt, normalizedCode, now)) {
                return new ReconciliationResult(
                        ReconciliationOutcome.ALREADY_RESOLVED, eventId, attempt.getStage(), "INPUT_NOT_REQUESTED");
            }
            log.warn("유실이 확정된 지연 분석 시도를 실패로 복구했다. postingId={}, stage={}, eventId={}, errorCode={}",
                    attempt.getPostingId(), attempt.getStage(), eventId, normalizedCode);
            return new ReconciliationResult(
                    ReconciliationOutcome.CONFIRMED_LOST_FAILED, eventId, attempt.getStage(), normalizedCode);
        });
    }

    private Long resolvePostingId(String eventId) {
        return attempts.findPostingIdByEventId(eventId)
                .or(() -> attemptService.restoreMissingAttempt(eventId)).orElse(null);
    }

    /** 비동기 대조 발행 직전에 지연·소유자·최신 시도를 다시 확인한다. 외부 I/O는 트랜잭션 밖에서 한다. */
    Optional<PostingAnalysisStatusCheckRequestedData> prepareAsyncCheck(String eventId, OffsetDateTime now) {
        PreparedCheck check = writeTx.execute(status -> prepareCheck(eventId, now));
        return Optional.ofNullable(check.request());
    }

    private PreparedCheck prepareCheck(String eventId, OffsetDateTime now) {
        PostingAnalysisAttempt attempt = attempts.findByEventId(eventId).orElse(null);
        if (attempt == null && attemptService.restoreMissingAttempt(eventId).isPresent()) {
            attempt = attempts.findByEventId(eventId).orElse(null);
        }
        if (attempt == null) {
            return PreparedCheck.early(new ReconciliationResult(
                    ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "ATTEMPT_NOT_FOUND"));
        }
        ApplicantJobPosting posting = postings.findById(attempt.getPostingId()).orElse(null);
        if (posting == null || posting.getApplicant().isDeleted()) {
            return PreparedCheck.early(new ReconciliationResult(
                    ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, attempt.getStage(), "POSTING_NOT_FOUND"));
        }
        ReconciliationResult guard = guardActiveCurrentAttempt(posting, attempt);
        if (guard != null) {
            return PreparedCheck.early(guard);
        }
        Duration threshold = recoveryProperties.delayThreshold(attempt.getStage()).orElse(null);
        if (attempt.delayStatusAt(now, threshold) != PostingAnalysisDelayStatus.DELAYED) {
            return PreparedCheck.early(new ReconciliationResult(
                    ReconciliationOutcome.SKIPPED_NOT_DELAYED, eventId, attempt.getStage(), "WITHIN_THRESHOLD"));
        }
        return PreparedCheck.ready(new PostingAnalysisStatusCheckRequestedData(
                attempt.getEventId(),
                attempt.getStage().name(),
                posting.getApplicant().getApplicantId(),
                posting.getPublicId(),
                attempt.getJdVersion(),
                attempt.getSubmissionVersion(),
                attempt.getRequestedAt()));
    }

    private ReconciliationResult applyUnderLock(PostingAnalysisStatusCheckCompletedData response, OffsetDateTime now) {
        String eventId = response.originalEventId();
        // 잠금 대기 전에 엔티티를 1차 캐시에 올리지 않도록 공고 PK만 먼저 조회한다.
        Long postingId = resolvePostingId(eventId);
        if (postingId == null) {
            return new ReconciliationResult(ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "ATTEMPT_NOT_FOUND");
        }
        ApplicantJobPosting lockedPosting = postings.findByIdForUpdate(postingId).orElse(null);
        if (lockedPosting == null || lockedPosting.getApplicant().isDeleted()) {
            return new ReconciliationResult(
                    ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "POSTING_NOT_FOUND");
        }
        PostingAnalysisAttempt attempt = attempts.findByEventId(eventId).orElse(null);
        if (attempt == null) {
            return new ReconciliationResult(
                    ReconciliationOutcome.SKIPPED_NOT_FOUND, eventId, null, "ATTEMPT_NOT_FOUND");
        }
        // Phase 2 동안 실제 완료 이벤트가 먼저 도착해 반영됐는지 잠금 안에서 다시 확인한다.
        ReconciliationResult guard = guardActiveCurrentAttempt(lockedPosting, attempt);
        if (guard != null) {
            return guard;
        }
        if (response.status() == null || !attempt.getStage().name().equals(response.stage())) {
            return new ReconciliationResult(
                    ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, eventId, attempt.getStage(), "STAGE_OR_STATUS_MISMATCH");
        }

        return switch (response.status()) {
            case IN_PROGRESS -> new ReconciliationResult(
                    ReconciliationOutcome.STILL_IN_PROGRESS, eventId, attempt.getStage(), "AI_STILL_PROCESSING");
            case LOOKUP_UNAVAILABLE -> new ReconciliationResult(
                    ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, eventId, attempt.getStage(),
                    StringUtils.hasText(response.failureReason()) ? response.failureReason() : "LOOKUP_UNAVAILABLE");
            case NOT_FOUND -> handleNotFound(attempt, now);
            case SUCCEEDED -> handleSucceeded(lockedPosting, attempt, response, now);
            case FAILED -> handleFailed(lockedPosting, attempt, response, now);
        };
    }

    private ReconciliationResult handleNotFound(PostingAnalysisAttempt attempt, OffsetDateTime now) {
        if (!recoveryProperties.treatNotFoundAsFailed()) {
            log.warn("AI 대조 결과가 NOT_FOUND이나 큐 잔류 가능성으로 실패 확정을 보류한다. postingId={}, stage={}, eventId={}",
                    attempt.getPostingId(), attempt.getStage(), attempt.getEventId());
            return new ReconciliationResult(
                    ReconciliationOutcome.NOT_FOUND_DEFERRED, attempt.getEventId(), attempt.getStage(),
                    "NOT_FOUND_POLICY_CONSERVATIVE");
        }
        if (!markReconciliationMissing(attempt, PostingAnalysisAttempt.AI_REQUEST_NOT_FOUND_CODE, now)) {
            return new ReconciliationResult(
                    ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), attempt.getStage(), "INPUT_NOT_REQUESTED");
        }
        log.warn("AI 대조 결과 NOT_FOUND를 정책에 따라 실패 확정했다. postingId={}, stage={}, eventId={}",
                attempt.getPostingId(), attempt.getStage(), attempt.getEventId());
        return new ReconciliationResult(
                ReconciliationOutcome.CONFIRMED_NOT_FOUND_FAILED, attempt.getEventId(), attempt.getStage(),
                PostingAnalysisAttempt.AI_REQUEST_NOT_FOUND_CODE);
    }

    private ReconciliationResult handleSucceeded(
            ApplicantJobPosting lockedPosting,
            PostingAnalysisAttempt attempt,
            PostingAnalysisStatusCheckCompletedData response,
            OffsetDateTime now) {
        if (attempt.getStage() == Stage.JD) {
            PostingJdAnalysisCompletedData jdData = response.jdResult();
            if (!isValidJdSuccess(lockedPosting, jdData)) {
                return new ReconciliationResult(
                        ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, attempt.getEventId(), Stage.JD,
                        "INVALID_JD_RECONCILED_PAYLOAD");
            }
            ApplyOutcome applyOutcome =
                    jdAnalysisService.applyLocked(lockedPosting, attempt.getEventId(), jdData, now);
            return switch (applyOutcome) {
                case SUCCEEDED -> new ReconciliationResult(
                        ReconciliationOutcome.REUSED_AI_SUCCESS, attempt.getEventId(), Stage.JD,
                        jdData.jdStatus().name());
                case REJECTED_AS_FAILED -> new ReconciliationResult(
                        ReconciliationOutcome.REJECTED_AI_SUCCESS_AS_FAILED, attempt.getEventId(), Stage.JD,
                        "RESULT_ACCEPTANCE_REJECTED");
                case FAILED -> new ReconciliationResult(
                        ReconciliationOutcome.CONFIRMED_FAILED, attempt.getEventId(), Stage.JD, "FAILED");
                case IGNORED -> new ReconciliationResult(
                        ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), Stage.JD, "IGNORED_ON_APPLY");
            };
        }
        PostingDocumentAnalysisCompletedData docData = response.documentResult();
        if (!isValidDocumentSuccess(lockedPosting, attempt, docData)) {
            return new ReconciliationResult(
                    ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, attempt.getEventId(), Stage.DOCUMENT,
                    "INVALID_DOCUMENT_RECONCILED_PAYLOAD");
        }
        ApplyOutcome applyOutcome = documentResultService.applyLocked(lockedPosting, attempt.getEventId(), docData, now);
        return switch (applyOutcome) {
            case SUCCEEDED -> new ReconciliationResult(
                    ReconciliationOutcome.REUSED_AI_SUCCESS, attempt.getEventId(), Stage.DOCUMENT, "ACCEPTED");
            case REJECTED_AS_FAILED -> new ReconciliationResult(
                    ReconciliationOutcome.REJECTED_AI_SUCCESS_AS_FAILED, attempt.getEventId(), Stage.DOCUMENT,
                    "RESULT_ACCEPTANCE_REJECTED");
            case FAILED -> new ReconciliationResult(
                    ReconciliationOutcome.CONFIRMED_FAILED, attempt.getEventId(), Stage.DOCUMENT, "FAILED");
            case IGNORED -> new ReconciliationResult(
                    ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), Stage.DOCUMENT, "IGNORED_ON_APPLY");
        };
    }

    private ReconciliationResult handleFailed(
            ApplicantJobPosting lockedPosting,
            PostingAnalysisAttempt attempt,
            PostingAnalysisStatusCheckCompletedData response,
            OffsetDateTime now) {
        if (attempt.getStage() == Stage.JD) {
            PostingJdAnalysisCompletedData jdData = response.jdResult();
            if (!isValidJdFailure(lockedPosting, jdData)) {
                return new ReconciliationResult(
                        ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, attempt.getEventId(), Stage.JD,
                        "INVALID_JD_FAILURE_PAYLOAD");
            }
            ApplyOutcome applyOutcome =
                    jdAnalysisService.applyLocked(lockedPosting, attempt.getEventId(), jdData, now);
            return applyOutcome == ApplyOutcome.FAILED
                    ? new ReconciliationResult(
                            ReconciliationOutcome.CONFIRMED_FAILED, attempt.getEventId(), Stage.JD,
                            jdData.error().code())
                    : new ReconciliationResult(
                            ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), Stage.JD, "IGNORED_ON_APPLY");
        }
        PostingDocumentAnalysisCompletedData docData = response.documentResult();
        if (!isValidDocumentFailure(lockedPosting, attempt, docData)) {
            return new ReconciliationResult(
                    ReconciliationOutcome.LOOKUP_FAILED_DEFERRED, attempt.getEventId(), Stage.DOCUMENT,
                    "INVALID_DOCUMENT_FAILURE_PAYLOAD");
        }
        ApplyOutcome applyOutcome = documentResultService.applyLocked(lockedPosting, attempt.getEventId(), docData, now);
        return applyOutcome == ApplyOutcome.FAILED
                ? new ReconciliationResult(
                        ReconciliationOutcome.CONFIRMED_FAILED, attempt.getEventId(), Stage.DOCUMENT,
                        docData.error().code())
                : new ReconciliationResult(
                        ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), Stage.DOCUMENT, "IGNORED_ON_APPLY");
    }

    private ReconciliationResult guardActiveCurrentAttempt(
            ApplicantJobPosting posting, PostingAnalysisAttempt attempt) {
        if (!attempt.isRequested()) {
            return new ReconciliationResult(
                    ReconciliationOutcome.ALREADY_RESOLVED, attempt.getEventId(), attempt.getStage(),
                    attempt.getStatus().name());
        }
        PostingAnalysisAttempt latest = attempts
                .findFirstByPostingIdAndStageOrderByAttemptIdDesc(attempt.getPostingId(), attempt.getStage())
                .orElse(null);
        if (latest != null && !latest.getEventId().equals(attempt.getEventId())) {
            return new ReconciliationResult(
                    ReconciliationOutcome.STALE_ATTEMPT, attempt.getEventId(), attempt.getStage(), "SUPERSEDED");
        }
        if (!matchesCurrentInput(posting, attempt)) {
            return new ReconciliationResult(
                    ReconciliationOutcome.STALE_ATTEMPT, attempt.getEventId(), attempt.getStage(),
                    "SUPERSEDED_INPUT_VERSION");
        }
        if (attemptService.acceptedEventId(attempt.getPostingId(), attempt.getStage()).isPresent()) {
            return new ReconciliationResult(
                    ReconciliationOutcome.ALREADY_ACCEPTED, attempt.getEventId(), attempt.getStage(), "STAGE_ACCEPTED");
        }
        return null;
    }

    private boolean matchesCurrentInput(ApplicantJobPosting posting, PostingAnalysisAttempt attempt) {
        if (attempt.getJdVersion() != posting.getJdVersion()) {
            return false;
        }
        if (attempt.getStage() == Stage.JD) {
            return true;
        }
        Integer latestSubmissionVersion = submissions
                .findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(posting.getJobPostingId())
                .map(PostingDocumentSubmission::getSubmissionVersion)
                .orElse(null);
        return latestSubmissionVersion != null && Objects.equals(attempt.getSubmissionVersion(), latestSubmissionVersion);
    }

    private boolean markReconciliationMissing(PostingAnalysisAttempt attempt, String errorCode, OffsetDateTime now) {
        if (attempt.getStage() == Stage.JD) {
            PostingJdAnalysis jd = jdAnalyses
                    .findByPosting_JobPostingIdAndJdVersion(attempt.getPostingId(), attempt.getJdVersion())
                    .orElse(null);
            if (jd == null || !jd.isRequested()) {
                return false;
            }
            jd.fail(PostingAnalysisAttempt.RECOVERY_RECONCILIATION_STAGE, errorCode, now);
            attempt.finishJd(false);
            return true;
        }
        PostingDocumentAnalysis document = documentAnalyses
                .findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        attempt.getPostingId(), attempt.getJdVersion(), attempt.getSubmissionVersion())
                .orElse(null);
        if (document == null || !document.isRequested()) {
            return false;
        }
        document.markFailed(PostingAnalysisAttempt.RECOVERY_RECONCILIATION_STAGE, errorCode, null, null, now);
        attempt.finishDocument(document, false);
        return true;
    }

    private static boolean isValidJdSuccess(ApplicantJobPosting posting, PostingJdAnalysisCompletedData data) {
        if (data == null || data.outcome() != PostingJdAnalysisCompletedData.Outcome.SUCCEEDED) {
            return false;
        }
        if (!Objects.equals(posting.getApplicant().getApplicantId(), data.applicantId())
                || !posting.getPublicId().equals(data.postingPublicId())) {
            return false;
        }
        if (data.jdStatus() == null || data.error() != null) {
            return false;
        }
        return data.jdStatus() != PostingJdAnalysis.JdStatus.OK || data.hasResult();
    }

    private static boolean isValidJdFailure(ApplicantJobPosting posting, PostingJdAnalysisCompletedData data) {
        if (data == null || data.outcome() != PostingJdAnalysisCompletedData.Outcome.FAILED) {
            return false;
        }
        if (!Objects.equals(posting.getApplicant().getApplicantId(), data.applicantId())
                || !posting.getPublicId().equals(data.postingPublicId())) {
            return false;
        }
        return data.error() != null
                && StringUtils.hasText(data.error().stage())
                && StringUtils.hasText(data.error().code())
                && !tooLong(data.error().stage(), ERROR_FIELD_MAX)
                && !tooLong(data.error().code(), ERROR_FIELD_MAX);
    }

    private static boolean isValidDocumentSuccess(
            ApplicantJobPosting posting, PostingAnalysisAttempt attempt, PostingDocumentAnalysisCompletedData data) {
        if (data == null || data.outcome() != PostingDocumentAnalysisCompletedData.Outcome.SUCCEEDED
                || data.error() != null) {
            return false;
        }
        return matchesDocumentIdentity(posting, attempt, data)
                && isValidPortfolioStatus(data.portfolioStatus())
                && !tooLong(data.job(), JOB_ROLE_MAX)
                && !tooLong(data.role(), JOB_ROLE_MAX)
                && !tooLong(data.portfolioStatus(), PORTFOLIO_STATUS_MAX)
                && !tooLong(data.portfolioIssue(), PORTFOLIO_ISSUE_MAX);
    }

    private static boolean isValidDocumentFailure(
            ApplicantJobPosting posting, PostingAnalysisAttempt attempt, PostingDocumentAnalysisCompletedData data) {
        if (data == null || data.outcome() != PostingDocumentAnalysisCompletedData.Outcome.FAILED) {
            return false;
        }
        return matchesDocumentIdentity(posting, attempt, data)
                && isValidPortfolioStatus(data.portfolioStatus())
                && data.error() != null
                && StringUtils.hasText(data.error().stage())
                && StringUtils.hasText(data.error().code())
                && !tooLong(data.error().stage(), ERROR_FIELD_MAX)
                && !tooLong(data.error().code(), ERROR_FIELD_MAX)
                && !tooLong(data.portfolioStatus(), PORTFOLIO_STATUS_MAX)
                && !tooLong(data.portfolioIssue(), PORTFOLIO_ISSUE_MAX);
    }

    private static boolean isValidPortfolioStatus(String portfolioStatus) {
        return portfolioStatus == null || PORTFOLIO_STATUSES.contains(portfolioStatus);
    }

    private static boolean matchesDocumentIdentity(
            ApplicantJobPosting posting, PostingAnalysisAttempt attempt, PostingDocumentAnalysisCompletedData data) {
        return Objects.equals(posting.getApplicant().getApplicantId(), data.applicantId())
                && posting.getPublicId().equals(data.postingPublicId())
                && Objects.equals(attempt.getJdVersion(), data.jdVersion())
                && Objects.equals(attempt.getSubmissionVersion(), data.submissionVersion());
    }

    private static boolean tooLong(String value, int max) {
        return value != null && value.codePointCount(0, value.length()) > max;
    }

    private static String normalizeErrorCode(String errorCode, String fallback) {
        if (!StringUtils.hasText(errorCode)) {
            return fallback;
        }
        String trimmed = errorCode.trim();
        return trimmed.length() <= ERROR_FIELD_MAX ? trimmed : trimmed.substring(0, ERROR_FIELD_MAX);
    }

    private record PreparedCheck(
            PostingAnalysisStatusCheckRequestedData request,
            ReconciliationResult earlyResult
    ) {
        static PreparedCheck ready(PostingAnalysisStatusCheckRequestedData request) {
            return new PreparedCheck(request, null);
        }

        static PreparedCheck early(ReconciliationResult result) {
            return new PreparedCheck(null, result);
        }
    }
}
