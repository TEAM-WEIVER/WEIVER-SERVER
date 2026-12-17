package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventIds;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.dto.response.PostingJdAnalysisResponseDTO;
import com.weiver.jobposting.event.PostingJdInput;
import com.weiver.jobposting.event.dto.PostingJdAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingJdAnalysisRequestedData;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PostingJdAnalysisService {

    private final ApplicantJobPostingRepository postings;
    private final PostingJdAnalysisRepository analyses;
    private final DomainEventPublisher publisher;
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
        var analysis = analyses.save(new PostingJdAnalysis(lockedPosting, lockedPosting.getJdVersion(),
                envelope.eventId(), envelope.occurredAt()));
        attempts.save(PostingAnalysisAttempt.first(analysis, submission));
        publishAfterCommit(envelope);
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
        publishAfterCommit(envelope);
        return attempt;
    }

    private static EventEnvelope<PostingJdAnalysisRequestedData> envelopeOf(ApplicantJobPosting posting) {
        return EventEnvelope.request(EventType.POSTING_JD_ANALYSIS_REQUESTED,
                PostingJdAnalysisRequestedData.from(PostingJdInput.from(posting)), EventIds.newEventId());
    }

    /** 요청이 이미 커밋됐으므로 전송 오류가 호출 경로를 실패로 바꾸지 않게 한다(#248과 같음). */
    private void publishAfterCommit(EventEnvelope<PostingJdAnalysisRequestedData> envelope) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    publisher.publish(envelope);
                } catch (RuntimeException ex) {
                    log.error("공고 JD 요청 발행 실패. eventId={}, exception={}",
                            envelope.eventId(), ex.getClass().getName());
                }
            }
        });
    }

    @Transactional
    public void complete(String correlationId, PostingJdAnalysisCompletedData data) {
        // 먼저 공고를 잠가 수정과 완료 처리가 같은 버전을 기준으로 동작하게 한다.
        ApplicantJobPosting posting = postings.findForAnalysisUpdate(data.postingPublicId(), data.applicantId())
                .orElse(null);
        if (posting == null || (data.jdVersion() != null && data.jdVersion() != posting.getJdVersion())) {
            return;
        }
        PostingJdAnalysis analysis = analyses.findByPosting_JobPostingIdAndJdVersion(
                posting.getJobPostingId(), posting.getJdVersion()).orElse(null);
        if (analysis == null || analysis.getStatus() != PostingJdAnalysis.Status.REQUESTED) {
            return;
        }
        var attempt = attempts.findByEventId(correlationId).orElse(null);
        if (attempt == null) {
            if (!analysis.getEventId().equals(correlationId)) {
                return;
            }
            attempt = PostingAnalysisAttempt.first(analysis, null);
            attempts.save(attempt);
        } else if (attempt.getStage() != PostingAnalysisAttempt.Stage.JD
                || attempt.getStatus() != PostingAnalysisAttempt.Status.REQUESTED
                || !attempt.getPostingId().equals(posting.getJobPostingId())
                || attempt.getJdVersion() != analysis.getJdVersion()) {
            return;
        }
        if (data.outcome() == PostingJdAnalysisCompletedData.Outcome.FAILED) {
            analysis.fail(data.error().stage(), data.error().code());
            attempt.finishJd(false);
            return;
        }
        boolean first = !analyses.existsByPosting_JobPostingIdAndStatus(
                posting.getJobPostingId(), PostingJdAnalysis.Status.SUCCEEDED);
        analysis.succeed(data.jdStatus(), data.result());
        attempt.finishJd(first);
        // '분석하기'에서 제출본을 확정한 시도만 같은 공고 잠금 안에서 서류 분석을 잇는다(INSUFFICIENT 포함).
        // 제출본이 없는 시도(버튼 도입 전 자동 요청)는 사용자가 다시 '분석하기'를 눌러야 서류를 요청한다.
        if (attempt.getSubmissionVersion() != null) {
            documentAnalysisRequests.requestIfReady(posting, attempt.getSubmissionVersion());
        }
    }
}
