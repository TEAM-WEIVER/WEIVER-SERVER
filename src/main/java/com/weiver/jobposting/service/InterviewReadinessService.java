package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Optional;

/**
 * 공고별 면접 준비 판정. 공고마다 JD와 서류 분석은 각각 최초 성공 1회만 인정하고, 면접은 서류 분석의 최초 성공 결과로 본다.
 *
 * <p>성공이 있는 단계는 이후 공고·서류 수정이나 다른 시도와 관계없이 완료다. 성공이 없으면 그 단계의 가장 최근 요청 행으로
 * 진행 중·실패를 알리고, 요청 행이 없으면 시작 전으로 본다. 조회 API와 면접 시작(#261)이 같은 판정을 쓴다.
 * 읽기만 하며 분석 요청·이벤트 발행을 하지 않는다.
 *
 * <p>조회 경로(readOnly)는 공고를 잠그지 않으므로 동시 회신과 겹치면 한 번의 응답이 순간적으로 어긋날 수 있다.
 * 면접 시작의 확정 판정은 공고를 잠근 트랜잭션에서 MANDATORY 경로로 한다.
 */
@Service
@RequiredArgsConstructor
public class InterviewReadinessService {

    private final ApplicantJobPostingService postingService;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository analyses;
    private final PostingAnalysisAttemptRepository attempts;

    /** 조회 API용. 소유한 공고가 아니면 JOB_POSTING_NOT_FOUND다. */
    @Transactional(readOnly = true)
    public InterviewReadiness evaluate(String applicantPublicId, String postingPublicId) {
        return judge(postingService.requireOwnedPosting(applicantPublicId, postingPublicId));
    }

    /**
     * 면접 진행용. 호출자의 트랜잭션 안에서 부른다.
     *
     * <p>면접 시작은 공고 행을 잠근 뒤 불러야 한다. 이미 시작한 세션이 job·role을 다시 읽을 때는 잠그지 않아도 된다.
     * 인정된 최초 서류 분석 성공은 공고당 하나이고 이후 바뀌지 않기 때문이다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public InterviewReadiness evaluate(ApplicantJobPosting posting) {
        return judge(posting);
    }

    private Optional<PostingDocumentAnalysis> documentOf(PostingAnalysisAttempt attempt) {
        return analyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                attempt.getPostingId(), attempt.getJdVersion(), attempt.getSubmissionVersion());
    }

    private InterviewReadiness judge(ApplicantJobPosting posting) {
        Long postingId = posting.getJobPostingId();
        String postingPublicId = posting.getPublicId();

        if (!jdAnalyses.existsByPosting_JobPostingIdAndStatus(postingId, PostingJdAnalysis.Status.SUCCEEDED)) {
            PostingJdAnalysis latestJd = attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, Stage.JD)
                    .map(PostingAnalysisAttempt::getJdAnalysis)
                    .or(() -> jdAnalyses.findFirstByPosting_JobPostingIdOrderByJdAnalysisIdDesc(postingId))
                    .orElse(null);
            if (latestJd == null) {
                return blocked(postingPublicId, PostingAnalysisProgressStatus.NOT_STARTED,
                        PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED);
            }
            return latestJd.getStatus() == PostingJdAnalysis.Status.FAILED
                    ? blocked(postingPublicId, PostingAnalysisProgressStatus.JD_FAILED, jdFailureGuidance(latestJd))
                    : blocked(postingPublicId, PostingAnalysisProgressStatus.JD_ANALYZING,
                            PostingAnalysisGuidanceType.ANALYSIS_IN_PROGRESS);
        }

        PostingDocumentAnalysis firstSuccess = attempts.findByPostingIdAndStageAndAcceptedTrue(postingId, Stage.DOCUMENT)
                .flatMap(this::documentOf)
                .or(() -> analyses.findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
                        postingId, PostingDocumentAnalysisStatus.SUCCEEDED))
                .orElse(null);
        if (firstSuccess != null) {
            return completed(postingPublicId, firstSuccess);
        }

        PostingDocumentAnalysis latest = attempts.findFirstByPostingIdAndStageOrderByAttemptIdDesc(postingId, Stage.DOCUMENT)
                .flatMap(this::documentOf)
                .or(() -> analyses.findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(postingId))
                .orElse(null);
        if (latest == null) {
            return blocked(postingPublicId, PostingAnalysisProgressStatus.NOT_STARTED,
                    PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED);
        }
        if (latest.isRequested()) {
            return blocked(postingPublicId, PostingAnalysisProgressStatus.DOCUMENT_ANALYZING,
                    PostingAnalysisGuidanceType.ANALYSIS_IN_PROGRESS);
        }
        // 인정된 성공이 없으므로 가장 최근 행은 FAILED다.
        return blocked(postingPublicId, PostingAnalysisProgressStatus.DOCUMENT_FAILED, documentFailureGuidance(latest));
    }

    /** 최초 성공 행으로 완료를 알린다. job·role이 없으면 면접을 막는다(수신 단계에서 거절하므로 방어용). */
    private static InterviewReadiness completed(String postingPublicId, PostingDocumentAnalysis firstSuccess) {
        boolean available = StringUtils.hasText(firstSuccess.getJob()) && StringUtils.hasText(firstSuccess.getRole());
        // 수신 단계에서 거절되므로 정상 흐름에서는 job·role 없는 성공 행에 도달하지 않는다(방어 분기).
        return new InterviewReadiness(postingPublicId, available,
                available ? null : PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED,
                PostingAnalysisProgressStatus.COMPLETED, false,
                firstSuccess.getDocumentAnalysisId(), firstSuccess.getJob(), firstSuccess.getRole());
    }

    /** 성공이 없는 상태. 실패 상태만 다시 시도할 수 있다. ID·job·role은 넣지 않는다. */
    private static InterviewReadiness blocked(String postingPublicId, PostingAnalysisProgressStatus status,
                                              PostingAnalysisGuidanceType guidance) {
        boolean retryable = status == PostingAnalysisProgressStatus.JD_FAILED
                || status == PostingAnalysisProgressStatus.DOCUMENT_FAILED;
        return new InterviewReadiness(postingPublicId, false, guidance, status, retryable, null, null, null);
    }

    /** 공고 내용이 부족해 서버가 거절한 행이면 그 사유를, 그 밖의 실패면 일반 실패 안내를 쓴다. */
    private static PostingAnalysisGuidanceType jdFailureGuidance(PostingJdAnalysis latest) {
        return latest.isRejectedOnAcceptance()
                && PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT.name().equals(latest.getErrorCode())
                ? PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT
                : PostingAnalysisGuidanceType.JD_ANALYSIS_FAILED;
    }

    /**
     * 서버가 성공 회신을 거절한 행이면 거절 사유를, 그 밖의 실패면 일반 실패 안내를 쓴다.
     * AI가 보낸 error·portfolio_status는 해석하지 않는다(S3 오류도 unavailable로 오기 때문이다).
     */
    private static PostingAnalysisGuidanceType documentFailureGuidance(PostingDocumentAnalysis latest) {
        if (latest.isRejectedOnAcceptance()) {
            if (PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED.name().equals(latest.getErrorCode())) {
                return PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED;
            }
            if (PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED.name().equals(latest.getErrorCode())) {
                return PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED;
            }
        }
        return PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED;
    }
}
