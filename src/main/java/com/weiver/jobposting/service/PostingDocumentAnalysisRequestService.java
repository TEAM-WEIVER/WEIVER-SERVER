package com.weiver.jobposting.service;

import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventIds;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisRequestedData;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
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

/**
 * 현재 JD 버전의 분석 성공과 최종 제출본이 모두 있으면 서류 분석을 요청한다.
 *
 * <p>JD 완료 처리와 '분석하기'(#265)가 공고 행을 잠근 트랜잭션 안에서 부른다. 두 경로가 같은 잠금을 차례로 잡으므로
 * 같은 공고·JD 버전·제출 버전 조합의 요청 행은 하나만 생기고 요청도 한 번만 발행한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostingDocumentAnalysisRequestService {

    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentSubmissionRepository submissions;
    private final PostingDocumentAnalysisRepository analyses;
    private final PostingDocumentSnapshotService snapshotService;
    private final DomainEventPublisher publisher;
    private final PostingAnalysisAttemptRepository attempts;
    private final PostingAnalysisAttemptService attemptService;

    /**
     * 요청 행이 있거나 새로 만들었으면 그 행을, 아직 준비되지 않았으면 빈 값을 돌려준다.
     * 이미 있는 조합은 상태와 관계없이 다시 요청하지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingDocumentAnalysis> requestIfReady(ApplicantJobPosting lockedPosting) {
        return requestIfReady(lockedPosting, null);
    }

    /** JD 시도에 제출본을 지정했으면 다른 제출본으로 바꿔 발행하지 않는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingDocumentAnalysis> requestIfReady(ApplicantJobPosting lockedPosting,
                                                            Integer expectedSubmissionVersion) {
        Long postingId = lockedPosting.getJobPostingId();
        int jdVersion = lockedPosting.getJdVersion();
        Optional<PostingJdAnalysis> jd = jdAnalyses.findCurrent(postingId, jdVersion);
        Optional<PostingDocumentSubmission> latest =
                submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(postingId);
        if (jd.isEmpty() || latest.isEmpty()) {
            return Optional.empty();
        }
        PostingDocumentSubmission submission = latest.get();
        if (expectedSubmissionVersion != null && expectedSubmissionVersion != submission.getSubmissionVersion()) {
            return Optional.empty();
        }
        Optional<PostingDocumentAnalysis> existing = analyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                postingId, jdVersion, submission.getSubmissionVersion());
        if (existing.isPresent()) {
            return existing;
        }

        var envelope = envelopeOf(lockedPosting, submission);
        PostingDocumentAnalysis analysis = analyses.saveAndFlush(
                PostingDocumentAnalysis.request(submission, jd.get(), envelope.eventId(), envelope.occurredAt()));
        attempts.save(PostingAnalysisAttempt.first(analysis));
        publishAfterCommit(envelope);
        return Optional.of(analysis);
    }

    /**
     * 실패가 확정된 (현재 JD 버전, 제출본) 서류 입력을 새 요청 ID로 다시 연다. 봉투를 먼저 만들어 그 ID·시각으로 시도를 남기고
     * 커밋 후 발행한다. 다시 열 수 없거나 다시 연 입력이 이 제출본이 아니면 빈 값이다(호출자가 거절해 롤백한다).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> retry(ApplicantJobPosting lockedPosting, PostingDocumentSubmission submission) {
        var envelope = envelopeOf(lockedPosting, submission);
        Optional<PostingAnalysisAttempt> attempt = attemptService.retryFailed(lockedPosting.getPublicId(),
                lockedPosting.getApplicant().getApplicantId(), PostingAnalysisAttempt.Stage.DOCUMENT,
                envelope.eventId(), envelope.occurredAt());
        if (attempt.isEmpty()
                || !Objects.equals(attempt.get().getSubmissionVersion(), submission.getSubmissionVersion())
                || attempt.get().getJdVersion() != lockedPosting.getJdVersion()) {
            return Optional.empty();
        }
        publishAfterCommit(envelope);
        return attempt;
    }

    /** 요청 data는 제출본 스냅샷 그대로다. 포트폴리오를 첨부하지 않은 제출본이면 portfolio가 null이다. */
    private EventEnvelope<PostingDocumentAnalysisRequestedData> envelopeOf(ApplicantJobPosting posting,
                                                                         PostingDocumentSubmission submission) {
        var data = PostingDocumentAnalysisRequestedData.of(posting.getApplicant().getApplicantId(),
                posting.getPublicId(), posting.getJdVersion(), submission.getSubmissionVersion(),
                snapshotService.fromDocument(submission.getSnapshot()));
        return EventEnvelope.request(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED, data, EventIds.newEventId());
    }

    /** #248의 JD 요청과 같이, 요청 행이 이미 커밋된 뒤의 전송 오류는 기록만 하고 호출 경로를 실패로 바꾸지 않는다. */
    private void publishAfterCommit(EventEnvelope<PostingDocumentAnalysisRequestedData> envelope) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    publisher.publish(envelope);
                } catch (RuntimeException ex) {
                    log.error("공고 서류 분석 요청 발행 실패. eventId={}, exception={}",
                            envelope.eventId(), ex.getClass().getName());
                }
            }
        });
    }
}
