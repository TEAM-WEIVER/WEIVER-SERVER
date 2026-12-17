package com.weiver.jobposting.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공고별 분석 상태에 따른 편집 잠금. 호출자는 공고 행을 잠근 트랜잭션 안에서 부른다.
 *
 * <p>분석이 진행 중이면 공고와 지원 서류를 모두 막는다. JD 최초 성공이 있으면 공고(분석 입력)를, 서류 최초 성공이 있으면
 * 지원 서류를 막는다. 진행 중 판정은 결과 수신과 같은 기준(현재 JD 버전, 최신 제출본)을 쓴다. 과거 버전의 요청 행은
 * 회신을 반영하지 않으므로 잠금 근거로 쓰지 않는다.
 */
@Service
@RequiredArgsConstructor
public class PostingEditLockService {

    private final PostingAnalysisAttemptService attemptService;
    private final PostingJdAnalysisRepository jdAnalyses;
    private final PostingDocumentAnalysisRepository documentAnalyses;
    private final PostingDocumentSubmissionRepository submissions;

    /** 공고의 분석 잠금 상태. DB에 저장하지 않는다. */
    public record LockState(boolean jdSucceeded, boolean documentSucceeded, boolean inProgress) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockState stateOf(ApplicantJobPosting lockedPosting) {
        Long postingId = lockedPosting.getJobPostingId();
        int jdVersion = lockedPosting.getJdVersion();
        boolean jdInProgress = jdAnalyses.findByPosting_JobPostingIdAndJdVersion(postingId, jdVersion)
                .map(jd -> jd.getStatus() == PostingJdAnalysis.Status.REQUESTED)
                .orElse(false);
        boolean documentInProgress = !jdInProgress && submissions
                .findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(postingId)
                .flatMap(latest -> documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(
                        postingId, jdVersion, latest.getSubmissionVersion()))
                .map(PostingDocumentAnalysis::isRequested)
                .orElse(false);
        return new LockState(
                attemptService.acceptedEventId(postingId, Stage.JD).isPresent(),
                attemptService.acceptedEventId(postingId, Stage.DOCUMENT).isPresent(),
                jdInProgress || documentInProgress);
    }

    /**
     * 공고(회사명·포지션·본문·URL) 수정 전 검사. JD 최초 성공이 있으면 서류 분석 진행 여부와 관계없이
     * {@code POSTING_JD_LOCKED}를 먼저 돌려준다. JD 성공 전 진행 중(JD 요청 중)이면 {@code POSTING_ANALYSIS_IN_PROGRESS}다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requirePostingEditable(ApplicantJobPosting lockedPosting) {
        LockState state = stateOf(lockedPosting);
        if (state.jdSucceeded()) {
            throw new BusinessException(ErrorCode.POSTING_JD_LOCKED);
        }
        if (state.inProgress()) {
            throw new BusinessException(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        }
    }

    /** 공고별 이력서·자기소개서·포트폴리오 쓰기와 서류 제출 전 검사. 진행 중 검사가 서류 최초 성공 검사보다 먼저다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireDocumentsEditable(ApplicantJobPosting lockedPosting) {
        LockState state = stateOf(lockedPosting);
        if (state.inProgress()) {
            throw new BusinessException(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        }
        if (state.documentSucceeded()) {
            throw new BusinessException(ErrorCode.POSTING_DOCUMENTS_LOCKED);
        }
    }
}
