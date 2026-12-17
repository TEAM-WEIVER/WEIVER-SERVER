package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PostingAnalysisAttemptService {

    private final ApplicantJobPostingRepository postings;
    private final PostingAnalysisAttemptRepository attempts;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository documents;
    private final PostingDocumentSubmissionRepository submissions;

    /** 시도 이력이 없는 기존 성공 건은 입력 행의 최초 요청 ID를 쓴다. */
    @Transactional(readOnly = true)
    public Optional<String> acceptedEventId(Long postingId, Stage stage) {
        return attempts.findAcceptedEventId(postingId, stage.name());
    }

    /** 실패가 확정된 현행 입력만 다시 연다. 호출자는 같은 트랜잭션에서 반환된 요청의 커밋 후 발행을 등록한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingAnalysisAttempt> retryFailed(String postingPublicId, Long applicantId, Stage stage,
                                                        String eventId, OffsetDateTime requestedAt) {
        Objects.requireNonNull(stage);
        var posting = postings.findForAnalysisUpdate(postingPublicId, applicantId).orElse(null);
        if (posting == null || acceptedEventId(posting.getJobPostingId(), stage).isPresent()) {
            return Optional.empty();
        }
        // 이력이 없는 기존 입력의 회신도 원래 요청에 도착해야 한다.
        if (attempts.existsInputEventId(eventId)) {
            throw new DataIntegrityViolationException("이미 분석 입력에 사용된 요청 ID입니다.");
        }
        return switch (stage) {
            case JD -> retryJd(posting, eventId, requestedAt);
            case DOCUMENT -> retryDocument(posting, eventId, requestedAt);
        };
    }

    private Optional<PostingAnalysisAttempt> retryJd(ApplicantJobPosting posting, String eventId, OffsetDateTime at) {
        var id = posting.getJobPostingId();
        var jd = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(id, posting.getJdVersion()).orElse(null);
        if (jd == null || jd.getStatus() != PostingJdAnalysis.Status.FAILED) {
            return Optional.empty();
        }
        if (attempts.findByEventId(jd.getEventId()).isEmpty()) {
            var original = PostingAnalysisAttempt.first(jd, null);
            original.finishJd(false);
            attempts.save(original);
        }
        var submission = submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(id).orElse(null);
        return Optional.of(attempts.save(PostingAnalysisAttempt.retry(jd, submission, eventId, at)));
    }

    private Optional<PostingAnalysisAttempt> retryDocument(ApplicantJobPosting posting, String eventId, OffsetDateTime at) {
        var id = posting.getJobPostingId();
        var document = submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(id)
                .flatMap(s -> documents.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        id, posting.getJdVersion(), s.getSubmissionVersion())).orElse(null);
        if (document == null || document.getStatus() != PostingDocumentAnalysisStatus.FAILED) {
            return Optional.empty();
        }
        if (attempts.findByEventId(document.getEventId()).isEmpty()) {
            var original = PostingAnalysisAttempt.first(document);
            original.finishDocument(document);
            attempts.save(original);
        } else if (document.isRejectedOnAcceptance()) {
            attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(id, Stage.DOCUMENT)
                    .ifPresent(previous -> previous.restoreRejectedReply(document));
        }
        return Optional.of(attempts.save(PostingAnalysisAttempt.retry(document, eventId, at)));
    }
}
