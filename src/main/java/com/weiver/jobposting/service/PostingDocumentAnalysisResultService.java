package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Outcome;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import com.weiver.jobposting.type.PostingPortfolioStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;

/**
 * 공고별 지원 서류 분석 완료 회신(#260)을 요청 행에 반영한다. 공고마다 서류 분석 성공은 최초 1회만 인정한다.
 *
 * <p>요청과 맞지 않거나 이미 성공이 있는 공고의 회신은 반영하지 않고 사유만 남긴다(ack). AI 성공 회신이라도 첨부 PDF를
 * 쓰지 못했거나 직군·직무가 비어 있으면 면접에 쓸 수 없으므로 {@link PostingDocumentAnalysis#rejectSuccess}로 실패에 둔다.
 * 과거 조합 행·재요청의 처리는 #207·#265에서 정한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostingDocumentAnalysisResultService {

    /** 서버 판정 거절 사유. 판정 서비스가 같은 이름의 안내로 바꾼다. */
    static final String PORTFOLIO_NOT_ANALYZED = PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED.name();
    static final String JOB_ROLE_UNRESOLVED = PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED.name();

    private final ApplicantJobPostingRepository postings;
    private final PostingDocumentSubmissionRepository submissions;
    private final PostingDocumentAnalysisRepository analyses;
    private final PostingAnalysisAttemptRepository attempts;

    /** 완료 결과 반영 결과(대조 재사용 경로와 결과 구분용). */
    public enum ApplyOutcome {
        SUCCEEDED,
        REJECTED_AS_FAILED,
        FAILED,
        IGNORED
    }

    @Transactional
    public void complete(String correlationId, PostingDocumentAnalysisCompletedData data) {
        // 1. 공고를 먼저 잠가 공고 수정·재제출·다른 회신과 같은 상태를 기준으로 판단한다. 소유자가 다르면 찾지 못한다.
        ApplicantJobPosting posting = postings.findForAnalysisUpdate(data.postingPublicId(), data.applicantId())
                .orElse(null);
        if (posting == null) {
            logIgnored(data, "POSTING_NOT_FOUND");
            return;
        }
        applyLocked(posting, correlationId, data, OffsetDateTime.now());
    }

    /** 공고 행 잠금 안에서 서류 완료 결과(실제 회신 또는 대조 재사용 결과)를 #260 수락 기준으로 반영한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApplyOutcome applyLocked(ApplicantJobPosting posting, String correlationId,
                                    PostingDocumentAnalysisCompletedData data, OffsetDateTime finishedAt) {
        // 2. 요청 event_id로 행을 찾는다.
        var attempt = attempts.findByEventId(correlationId).orElse(null);
        if (attempt != null) {
            if (attempt.getStage() != PostingAnalysisAttempt.Stage.DOCUMENT
                    || !attempt.isRequested()
                    || !attempt.getPostingId().equals(posting.getJobPostingId())) {
                logIgnored(data, "ATTEMPT_MISMATCH");
                return ApplyOutcome.IGNORED;
            }
            var latestAttempt = attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(
                    posting.getJobPostingId(), PostingAnalysisAttempt.Stage.DOCUMENT).orElse(null);
            if (latestAttempt != null && !latestAttempt.getEventId().equals(attempt.getEventId())) {
                logIgnored(data, "STALE_ATTEMPT");
                return ApplyOutcome.IGNORED;
            }
        }
        PostingDocumentAnalysis analysis = attempt == null
                ? analyses.findByEventId(correlationId).orElse(null)
                : analyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        attempt.getPostingId(), attempt.getJdVersion(), attempt.getSubmissionVersion()).orElse(null);
        if (analysis == null) {
            logIgnored(data, "ANALYSIS_NOT_FOUND");
            return ApplyOutcome.IGNORED;
        }
        if (attempt == null && attempts.existsByPostingIdAndStageAndJdVersionAndSubmissionVersion(
                posting.getJobPostingId(), PostingAnalysisAttempt.Stage.DOCUMENT,
                analysis.getJdVersion(), analysis.getSubmissionVersion())) {
            logIgnored(data, "STALE_ATTEMPT");
            return ApplyOutcome.IGNORED;
        }
        // 3. 잠근 공고의 행인지.
        if (!posting.getJobPostingId().equals(analysis.getJobPosting().getJobPostingId())) {
            logIgnored(data, "POSTING_MISMATCH");
            return ApplyOutcome.IGNORED;
        }
        // 4. 회신의 공고·두 버전이 요청과 같은지.
        if (!analysis.matches(data.postingPublicId(), data.jdVersion(), data.submissionVersion())) {
            logIgnored(data, "REQUEST_MISMATCH");
            return ApplyOutcome.IGNORED;
        }
        // 5. 현재 JD 버전과 최신 제출본의 회신인지.
        if (data.jdVersion() != posting.getJdVersion()) {
            logIgnored(data, "NOT_CURRENT_JD_VERSION");
            return ApplyOutcome.IGNORED;
        }
        PostingDocumentSubmission latest = submissions
                .findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(posting.getJobPostingId())
                .orElse(null);
        if (latest == null || data.submissionVersion() != latest.getSubmissionVersion()) {
            logIgnored(data, "NOT_LATEST_SUBMISSION");
            return ApplyOutcome.IGNORED;
        }
        // 6. 아직 회신을 받지 않은 요청인지.
        if (!analysis.isRequested()) {
            logIgnored(data, "NOT_REQUESTED", analysis.getStatus());
            return ApplyOutcome.IGNORED;
        }
        // 7. 공고에 이미 인정된 성공이 있으면 늦은 회신이다. 행은 REQUESTED로 둔다.
        if (attempts.findAcceptedEventId(posting.getJobPostingId(), PostingAnalysisAttempt.Stage.DOCUMENT.name()).isPresent()
                || analyses.findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
                        posting.getJobPostingId(), PostingDocumentAnalysisStatus.SUCCEEDED).isPresent()) {
            logIgnored(data, "ALREADY_SUCCEEDED");
            return ApplyOutcome.IGNORED;
        }

        // 8. 반영. 4·5단계로 latest가 이 요청의 제출본임이 확인됐다.
        if (attempt == null) {
            attempt = PostingAnalysisAttempt.first(analysis);
            attempts.save(attempt);
        }
        ApplyOutcome outcome = applyResult(analysis, latest, data, finishedAt);
        attempt.finishDocument(analysis);
        return outcome;
    }

    private ApplyOutcome applyResult(PostingDocumentAnalysis analysis, PostingDocumentSubmission latest,
                                     PostingDocumentAnalysisCompletedData data, OffsetDateTime finishedAt) {
        if (data.outcome() == Outcome.FAILED) {
            analysis.markFailed(data.error().stage(), data.error().code(), data.portfolioStatus(),
                    data.portfolioIssue(), finishedAt);
            return ApplyOutcome.FAILED;
        }
        String rejection = rejectionReason(latest, data);
        if (rejection != null) {
            // AI 원문은 행에 보존하고, 로그에는 값 대신 누락 여부만 남긴다.
            log.warn("공고 서류 분석 성공 회신을 인정하지 않는다. postingPublicId={}, jdVersion={}, submissionVersion={}, "
                            + "reason={}, jobMissing={}, roleMissing={}",
                    data.postingPublicId(), data.jdVersion(), data.submissionVersion(), rejection,
                    !StringUtils.hasText(data.job()), !StringUtils.hasText(data.role()));
            analysis.rejectSuccess(rejection, data.job(), data.role(), data.portfolioStatus(), data.portfolioIssue(),
                    finishedAt);
            return ApplyOutcome.REJECTED_AS_FAILED;
        }
        analysis.markSucceeded(data.job(), data.role(), data.portfolioStatus(), data.portfolioIssue(), finishedAt);
        return ApplyOutcome.SUCCEEDED;
    }

    /** 성공 회신을 인정하지 않을 사유. 인정하면 null이다. 두 사유가 겹치면 포트폴리오 사유를 쓴다. */
    private static String rejectionReason(PostingDocumentSubmission submission,
                                          PostingDocumentAnalysisCompletedData data) {
        if (!portfolioAnalyzed(submission, data)) {
            return PORTFOLIO_NOT_ANALYZED;
        }
        if (!StringUtils.hasText(data.job()) || !StringUtils.hasText(data.role())) {
            return JOB_ROLE_UNRESOLVED;
        }
        return null;
    }

    /** 첨부했으면 pdf이고 issue가 없어야, 첨부하지 않았으면 none이어야 한다. 그 밖의 값은 모두 불인정이다. */
    private static boolean portfolioAnalyzed(PostingDocumentSubmission submission,
                                             PostingDocumentAnalysisCompletedData data) {
        PostingPortfolioStatus status = PostingPortfolioStatus.fromRaw(data.portfolioStatus());
        if (submission.getPortfolioFileKey() != null) {
            return status == PostingPortfolioStatus.PDF && data.portfolioIssue() == null;
        }
        return status == PostingPortfolioStatus.NONE;
    }

    private void logIgnored(PostingDocumentAnalysisCompletedData data, String reason) {
        logIgnored(data, reason, null);
    }

    /** status는 요청 행 상태를 알릴 때만 넣는다(NOT_REQUESTED). */
    private void logIgnored(PostingDocumentAnalysisCompletedData data, String reason,
                            PostingDocumentAnalysisStatus status) {
        log.warn("공고 서류 분석 완료 회신을 반영하지 않는다. postingPublicId={}, jdVersion={}, submissionVersion={}, "
                        + "outcome={}, reason={}, status={}",
                data.postingPublicId(), data.jdVersion(), data.submissionVersion(), data.outcome(), reason, status);
    }
}
