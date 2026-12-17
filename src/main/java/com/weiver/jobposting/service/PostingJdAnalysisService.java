package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventIds;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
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
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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

    @Transactional(readOnly = true)
    public PostingJdAnalysisResponseDTO get(String applicantPublicId, String postingPublicId) {
        var posting = postingService.requireOwnedPosting(applicantPublicId, postingPublicId);
        int version = posting.getJdVersion();
        return analyses.findByPosting_JobPostingIdAndJdVersion(posting.getJobPostingId(), version)
                .map(PostingJdAnalysisResponseDTO::from)
                .orElseGet(() -> new PostingJdAnalysisResponseDTO(version, "NOT_REQUESTED", null, null));
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void request(PostingJdInput input) {
        var envelope = EventEnvelope.request(EventType.POSTING_JD_ANALYSIS_REQUESTED,
                PostingJdAnalysisRequestedData.from(input), EventIds.newEventId());
        var analysis = analyses.save(new PostingJdAnalysis(postings.getReferenceById(input.postingId()),
                input.jdVersion(), envelope.eventId(), envelope.occurredAt()));
        attempts.save(PostingAnalysisAttempt.first(analysis, null));
        // 공고와 요청이 이미 커밋됐으므로 전송 오류가 등록·수정 응답을 실패로 바꾸지 않게 한다.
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
        // 서류가 먼저 제출됐으면 같은 공고 잠금 안에서 서류 분석을 요청한다(INSUFFICIENT 포함).
        if (attempt.getSubmissionVersion() == null) {
            documentAnalysisRequests.requestIfReady(posting);
        } else {
            documentAnalysisRequests.requestIfReady(posting, attempt.getSubmissionVersion());
        }
    }
}
