package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.util.EventIds;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.dto.response.PostingJdAnalysisResponseDTO;
import com.weiver.jobposting.event.PostingJdInput;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingJdAnalysisRequestedData;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService.ApplyOutcome;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PostingJdAnalysisService {

    /** 서버 판정 거절 사유. 판정 서비스가 같은 이름의 안내로 바꾼다. */
    static final String JD_CONTENT_INSUFFICIENT = PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT.name();

    private final ApplicantJobPostingRepository postings;
    private final PostingJdAnalysisRepository analyses;
    private final PostingAnalysisPublishHelper publisher;
    private final ApplicantJobPostingService postingService;
    private final PostingDocumentAnalysisRequestService documentAnalysisRequests;
    private final PostingAnalysisAttemptRepository attempts;
    private final PostingAnalysisAttemptService attemptService;

    @Transactional(readOnly = true)
    public PostingJdAnalysisResponseDTO get(String applicantPublicId, String postingPublicId) {
        var posting = postingService.requireOwnedPosting(applicantPublicId, postingPublicId);
        int version = posting.getJdVersion();
        return analyses.findByPosting_JobPostingIdAndJdVersion(posting.getJobPostingId(), version)
                .map(PostingJdAnalysisResponseDTO::from)
                .orElseGet(() -> new PostingJdAnalysisResponseDTO(version, "NOT_REQUESTED", null, null));
    }

    /**
     * 현재 JD 버전의 첫 요청. '분석하기'에서 확정한 제출본을 시도에 붙여, JD가 성공하면 그 제출본으로 서류 분석을 잇는다.
     * 요청 행과 시도를 저장하고 커밋 후 발행한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostingJdAnalysis requestFor(ApplicantJobPosting lockedPosting, PostingDocumentSubmission submission) {
        var envelope = envelopeOf(lockedPosting);
        var analysis = attemptService.openJdAttempt(lockedPosting, submission, envelope.eventId(), envelope.occurredAt())
                .orElseThrow(() -> new BusinessException(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE))
                .getJdAnalysis();
        publisher.publishAfterCommit(envelope);
        return analysis;
    }

    /**
     * 실패가 확정된 현재 JD 입력을 새 요청 ID로 다시 연다. 봉투를 먼저 만들어 그 ID·시각으로 시도를 남긴다.
     * 다시 열 수 없거나 시도에 붙은 제출본이 확정한 제출본과 다르면 빈 값이다(호출자가 거절해 트랜잭션을 롤백한다).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> retry(ApplicantJobPosting lockedPosting,
                                                  PostingDocumentSubmission submission) {
        var envelope = envelopeOf(lockedPosting);
        Optional<PostingAnalysisAttempt> attempt = attemptService.retryFailed(lockedPosting.getPublicId(),
                lockedPosting.getApplicant().getApplicantId(), PostingAnalysisAttempt.Stage.JD,
                envelope.eventId(), envelope.occurredAt());
        if (attempt.isEmpty()
                || !Objects.equals(attempt.get().getSubmissionVersion(), submission.getSubmissionVersion())) {
            return Optional.empty();
        }
        publisher.publishAfterCommit(envelope);
        return attempt;
    }

    private static EventEnvelope<PostingJdAnalysisRequestedData> envelopeOf(ApplicantJobPosting posting) {
        return EventEnvelope.request(EventType.POSTING_JD_ANALYSIS_REQUESTED,
                PostingJdAnalysisRequestedData.from(PostingJdInput.from(posting)), EventIds.newEventId());
    }

    @Transactional
    public void complete(String correlationId, PostingJdAnalysisCompletedData data) {
        // 먼저 공고를 잠가 수정과 완료 처리가 같은 버전을 기준으로 동작하게 한다.
        ApplicantJobPosting posting = postings.findForAnalysisUpdate(data.postingPublicId(), data.applicantId())
                .orElse(null);
        if (posting == null) {
            return;
        }
        applyLocked(posting, correlationId, data, OffsetDateTime.now());
    }

    /**
     * 공고 행 잠금 안에서 JD 완료 결과(실제 회신 또는 대조 재사용 결과)를 반영한다.
     * AI가 성공으로 보냈어도 공고 내용이 부족하면(INSUFFICIENT) 실패로 두어 공고를 고쳐 다시 분석할 수 있게 한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApplyOutcome applyLocked(ApplicantJobPosting posting, String correlationId,
                                    PostingJdAnalysisCompletedData data, OffsetDateTime finishedAt) {
        if (posting == null || (data.jdVersion() != null && data.jdVersion() != posting.getJdVersion())) {
            return ApplyOutcome.IGNORED;
        }
        PostingJdAnalysis analysis = analyses.findByPosting_JobPostingIdAndJdVersion(
                posting.getJobPostingId(), posting.getJdVersion()).orElse(null);
        if (analysis == null || !analysis.isRequested()) {
            return ApplyOutcome.IGNORED;
        }
        var attempt = attempts.findByEventId(correlationId).orElse(null);
        if (attempt == null) {
            if (!analysis.getEventId().equals(correlationId)
                    || attempts.existsByPostingIdAndStageAndJdVersion(
                            posting.getJobPostingId(), PostingAnalysisAttempt.Stage.JD, analysis.getJdVersion())) {
                return ApplyOutcome.IGNORED;
            }
            attempt = PostingAnalysisAttempt.first(analysis, null);
            attempts.save(attempt);
        } else {
            if (attempt.getStage() != PostingAnalysisAttempt.Stage.JD
                    || !attempt.isRequested()
                    || !attempt.getPostingId().equals(posting.getJobPostingId())
                    || attempt.getJdVersion() != analysis.getJdVersion()) {
                return ApplyOutcome.IGNORED;
            }
            var latest = attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(
                    posting.getJobPostingId(), PostingAnalysisAttempt.Stage.JD).orElse(null);
            if (latest != null && !latest.getEventId().equals(attempt.getEventId())) {
                return ApplyOutcome.IGNORED;
            }
        }
        if (data.outcome() == PostingJdAnalysisCompletedData.Outcome.FAILED) {
            analysis.fail(data.error().stage(), data.error().code(), finishedAt);
            attempt.finishJd(false);
            return ApplyOutcome.FAILED;
        }
        if (data.jdStatus() == PostingJdAnalysis.JdStatus.INSUFFICIENT) {
            log.warn("공고 JD 분석 성공 회신을 인정하지 않는다. postingPublicId={}, jdVersion={}, reason={}",
                    posting.getPublicId(), analysis.getJdVersion(), JD_CONTENT_INSUFFICIENT);
            analysis.fail(PostingDocumentAnalysis.RESULT_ACCEPTANCE_STAGE, JD_CONTENT_INSUFFICIENT, finishedAt);
            attempt.finishJd(false);
            return ApplyOutcome.REJECTED_AS_FAILED;
        }
        boolean first = !analyses.existsByPosting_JobPostingIdAndStatus(
                posting.getJobPostingId(), PostingJdAnalysis.Status.SUCCEEDED)
                && attempts.findByPostingIdAndStageAndAcceptedTrue(
                        posting.getJobPostingId(), PostingAnalysisAttempt.Stage.JD).isEmpty();
        analysis.succeed(data.jdStatus(), data.result(), finishedAt);
        attempt.finishJd(first);
        // '분석하기'에서 제출본을 확정한 시도만 같은 공고 잠금 안에서 서류 분석을 잇는다.
        // 제출본이 없는 시도(버튼 도입 전 자동 요청)는 사용자가 다시 '분석하기'를 눌러야 서류를 요청한다.
        if (attempt.getSubmissionVersion() != null) {
            documentAnalysisRequests.requestIfReady(posting, attempt.getSubmissionVersion());
        }
        return ApplyOutcome.SUCCEEDED;
    }
}
