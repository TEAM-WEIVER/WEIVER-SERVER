package com.weiver.jobposting.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.dto.response.PostingAnalysisStartResponseDTO;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * '분석하기'와 '다시 시도'(#265). 공고 JD·지원 서류 분석은 이 경로로만 요청한다.
 *
 * <p>공고 행을 잠가 동시 클릭을 직렬화한 뒤 상태를 검사하고, 현재 서류를 제출본으로 확정한다. JD 최초 성공이 없으면 JD를,
 * 있으면 서류를 요청한다. 실패한 입력은 공통 시도 서비스로 다시 열고, 모든 발행은 커밋 후에 한다. 거절하면 확정한 제출본과
 * 다시 연 시도가 함께 롤백된다.
 */
@Service
@RequiredArgsConstructor
public class PostingAnalysisRequestService {

    private final ApplicantJobPostingService postingService;
    private final PostingEditLockService editLock;
    private final PostingDocumentSubmissionService submissionService;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository documentAnalyses;
    private final PostingJdAnalysisService jdAnalysisService;
    private final PostingDocumentAnalysisRequestService documentRequests;

    @Transactional
    public PostingAnalysisStartResponseDTO request(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = postingService.requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        PostingEditLockService.LockState state = editLock.stateOf(posting);
        if (state.documentSucceeded()) {
            throw new BusinessException(ErrorCode.POSTING_ANALYSIS_ALREADY_COMPLETED);
        }
        if (state.inProgress()) {
            throw new BusinessException(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        }
        PostingDocumentSubmission submission = submissionService.confirm(posting, applicantPublicId, postingPublicId);
        return state.jdSucceeded() ? requestDocument(posting, submission) : requestJd(posting, submission);
    }

    /** JD 최초 성공이 없다. 현재 JD 버전의 요청 행이 없으면 첫 요청, 실패했으면 재시도다. */
    private PostingAnalysisStartResponseDTO requestJd(ApplicantJobPosting posting, PostingDocumentSubmission submission) {
        PostingJdAnalysis current = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(
                posting.getJobPostingId(), posting.getJdVersion()).orElse(null);
        if (current == null) {
            jdAnalysisService.requestFor(posting, submission);
        } else if (current.getStatus() == PostingJdAnalysis.Status.FAILED) {
            jdAnalysisService.retry(posting, submission).orElseThrow(PostingAnalysisRequestService::notAvailable);
        } else {
            // 진행 중은 앞에서 거절했다. 최초 성공 기록 없이 성공 행만 있는 상태는 요청하지 않는다.
            throw notAvailable();
        }
        return PostingAnalysisStartResponseDTO.jd(posting.getPublicId());
    }

    /** JD 최초 성공이 있다. (현재 JD 버전, 제출본) 요청 행이 없으면 첫 요청, 실패했으면 재시도다. */
    private PostingAnalysisStartResponseDTO requestDocument(ApplicantJobPosting posting,
                                                            PostingDocumentSubmission submission) {
        // 과거 데이터에서 성공한 JD 버전과 현재 버전이 다르면 서류를 요청할 JD 결과가 없다.
        if (jdAnalyses.findCurrent(posting.getJobPostingId(), posting.getJdVersion()).isEmpty()) {
            throw notAvailable();
        }
        PostingDocumentAnalysis current = documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                posting.getJobPostingId(), posting.getJdVersion(), submission.getSubmissionVersion()).orElse(null);
        if (current == null) {
            documentRequests.requestIfReady(posting, submission.getSubmissionVersion())
                    .orElseThrow(PostingAnalysisRequestService::notAvailable);
        } else if (current.getStatus() == PostingDocumentAnalysisStatus.FAILED) {
            documentRequests.retry(posting, submission).orElseThrow(PostingAnalysisRequestService::notAvailable);
        } else {
            throw notAvailable();
        }
        return PostingAnalysisStartResponseDTO.document(posting.getPublicId());
    }

    private static BusinessException notAvailable() {
        return new BusinessException(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
    }
}
