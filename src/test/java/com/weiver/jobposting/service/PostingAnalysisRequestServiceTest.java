package com.weiver.jobposting.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.service.PostingEditLockService.LockState;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PostingAnalysisRequestServiceTest {

    private static final String OWNER = "owner";
    private static final String POSTING = "posting";
    private static final long POSTING_ID = 10L;
    private static final int JD_VERSION = 1;

    @Mock private ApplicantJobPostingService postingService;
    @Mock private PostingEditLockService editLock;
    @Mock private PostingDocumentSubmissionService submissionService;
    @Mock private PostingJdAnalysisRepository jdAnalyses;
    @Mock private PostingDocumentAnalysisRepository documentAnalyses;
    @Mock private PostingJdAnalysisService jdAnalysisService;
    @Mock private PostingDocumentAnalysisRequestService documentRequests;
    @InjectMocks private PostingAnalysisRequestService service;

    private final ApplicantJobPosting posting = ApplicantJobPosting.builder()
            .jobPostingId(POSTING_ID).publicId(POSTING).jdVersion(JD_VERSION).build();
    private final PostingDocumentSubmission submission =
            PostingDocumentSubmission.submit(posting, 1, Map.of(), "hash", null, OffsetDateTime.now());

    @BeforeEach
    void lockPosting() {
        given(postingService.requireOwnedPostingForUpdate(OWNER, POSTING)).willReturn(posting);
        given(submissionService.confirm(posting, OWNER, POSTING)).willReturn(submission);
    }

    @Test
    @DisplayName("서류 최초 성공이 있으면 409 POSTING_ANALYSIS_ALREADY_COMPLETED이고 제출본을 확정하지 않는다")
    void rejectsCompleted() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(true, true, false));

        // when, then
        assertRejected(ErrorCode.POSTING_ANALYSIS_ALREADY_COMPLETED);
        then(submissionService).should(never()).confirm(any(), any(), any());
    }

    @Test
    @DisplayName("분석이 진행 중이면 409 POSTING_ANALYSIS_IN_PROGRESS이고 제출본을 확정하지 않는다")
    void rejectsInProgress() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(false, false, true));

        // when, then
        assertRejected(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        then(submissionService).should(never()).confirm(any(), any(), any());
        then(jdAnalysisService).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("필수 서류가 없으면 제출본 확정의 409 POSTING_DOCUMENTS_INCOMPLETE를 그대로 전달하고 요청하지 않는다")
    void propagatesIncompleteDocuments() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(false, false, false));
        given(submissionService.confirm(posting, OWNER, POSTING))
                .willThrow(new BusinessException(ErrorCode.POSTING_DOCUMENTS_INCOMPLETE));

        // when, then
        assertRejected(ErrorCode.POSTING_DOCUMENTS_INCOMPLETE);
        then(jdAnalysisService).shouldHaveNoInteractions();
        then(documentRequests).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("JD 요청 행이 없으면 확정한 제출본으로 첫 JD 요청을 하고 JD_ANALYZING을 돌려준다")
    void requestsFirstJd() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(false, false, false));
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION)).willReturn(Optional.empty());

        // when
        var response = service.request(OWNER, POSTING);

        // then
        then(jdAnalysisService).should().requestFor(posting, submission);
        then(jdAnalysisService).should(never()).retry(any(), any());
        assertThat(response.requestedStage()).isEqualTo(PostingAnalysisAttempt.Stage.JD);
        assertThat(response.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.JD_ANALYZING);
        assertThat(response.postingPublicId()).isEqualTo(POSTING);
    }

    @Test
    @DisplayName("현재 JD가 실패했으면 재시도하고, 다시 열 수 없으면 409 POSTING_ANALYSIS_NOT_AVAILABLE이다")
    void retriesFailedJd() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(false, false, false));
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION))
                .willReturn(Optional.of(jd(PostingJdAnalysis.Status.FAILED)));
        given(jdAnalysisService.retry(posting, submission))
                .willReturn(Optional.of(mock(PostingAnalysisAttempt.class)))
                .willReturn(Optional.empty());

        // when, then
        assertThat(service.request(OWNER, POSTING).requestedStage()).isEqualTo(PostingAnalysisAttempt.Stage.JD);
        assertRejected(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
        then(jdAnalysisService).should(never()).requestFor(any(), any());
    }

    @Test
    @DisplayName("최초 성공 기록 없이 현재 JD가 성공 상태면 요청하지 않고 409 POSTING_ANALYSIS_NOT_AVAILABLE이다")
    void rejectsInconsistentJd() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(false, false, false));
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION))
                .willReturn(Optional.of(jd(PostingJdAnalysis.Status.SUCCEEDED)));

        // when, then
        assertRejected(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
        then(jdAnalysisService).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("JD 최초 성공이 있고 서류 요청 행이 없으면 확정한 제출본 버전으로 서류를 요청하고 DOCUMENT_ANALYZING을 돌려준다")
    void requestsFirstDocument() {
        // given
        PostingJdAnalysis jd = jd(PostingJdAnalysis.Status.SUCCEEDED);
        given(editLock.stateOf(posting)).willReturn(new LockState(true, false, false));
        given(jdAnalyses.findCurrent(POSTING_ID, JD_VERSION)).willReturn(Optional.of(jd));
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(POSTING_ID, JD_VERSION, 1))
                .willReturn(Optional.empty());
        given(documentRequests.requestIfReady(posting, 1))
                .willReturn(Optional.of(PostingDocumentAnalysis.request(submission, jd, "doc", OffsetDateTime.now())));

        // when
        var response = service.request(OWNER, POSTING);

        // then
        assertThat(response.requestedStage()).isEqualTo(PostingAnalysisAttempt.Stage.DOCUMENT);
        assertThat(response.analysisStatus()).isEqualTo(PostingAnalysisProgressStatus.DOCUMENT_ANALYZING);
        then(jdAnalysisService).shouldHaveNoInteractions();
        then(documentRequests).should(never()).retry(any(), any());
    }

    @Test
    @DisplayName("서류 요청을 만들 수 없으면 409 POSTING_ANALYSIS_NOT_AVAILABLE이다")
    void rejectsWhenDocumentNotReady() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(true, false, false));
        given(jdAnalyses.findCurrent(POSTING_ID, JD_VERSION)).willReturn(Optional.of(jd(PostingJdAnalysis.Status.SUCCEEDED)));
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(POSTING_ID, JD_VERSION, 1))
                .willReturn(Optional.empty());
        given(documentRequests.requestIfReady(posting, 1)).willReturn(Optional.empty());

        // when, then
        assertRejected(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
    }

    @Test
    @DisplayName("같은 제출본의 서류 분석이 실패했으면 JD 요청 없이 서류만 재시도한다")
    void retriesFailedDocument() {
        // given
        PostingJdAnalysis jd = jd(PostingJdAnalysis.Status.SUCCEEDED);
        PostingDocumentAnalysis failed = PostingDocumentAnalysis.request(submission, jd, "doc", OffsetDateTime.now());
        failed.markFailed("DOC", "ERR", null, null, OffsetDateTime.now());
        given(editLock.stateOf(posting)).willReturn(new LockState(true, false, false));
        given(jdAnalyses.findCurrent(POSTING_ID, JD_VERSION)).willReturn(Optional.of(jd));
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(POSTING_ID, JD_VERSION, 1))
                .willReturn(Optional.of(failed));
        given(documentRequests.retry(posting, submission))
                .willReturn(Optional.of(mock(PostingAnalysisAttempt.class)))
                .willReturn(Optional.empty());

        // when, then
        assertThat(service.request(OWNER, POSTING).requestedStage()).isEqualTo(PostingAnalysisAttempt.Stage.DOCUMENT);
        assertRejected(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
        then(jdAnalysisService).shouldHaveNoInteractions();
        then(documentRequests).should(never()).requestIfReady(any(), any());
    }

    @Test
    @DisplayName("JD 성공 기록은 있지만 현재 JD 버전의 성공이 없으면(과거 데이터) 409 POSTING_ANALYSIS_NOT_AVAILABLE이다")
    void rejectsWhenCurrentJdNotSucceeded() {
        // given
        given(editLock.stateOf(posting)).willReturn(new LockState(true, false, false));
        given(jdAnalyses.findCurrent(POSTING_ID, JD_VERSION)).willReturn(Optional.empty());

        // when, then
        assertRejected(ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE);
        then(documentRequests).shouldHaveNoInteractions();
        then(jdAnalysisService).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("타인·없는 공고면 공고 잠금의 404 JOB_POSTING_NOT_FOUND를 그대로 전달한다")
    void propagatesNotFound() {
        // given
        given(postingService.requireOwnedPostingForUpdate(OWNER, POSTING))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        // when, then
        assertRejected(ErrorCode.JOB_POSTING_NOT_FOUND);
        then(editLock).shouldHaveNoInteractions();
    }

    private PostingJdAnalysis jd(PostingJdAnalysis.Status status) {
        var jd = new PostingJdAnalysis(posting, JD_VERSION, "jd", OffsetDateTime.now());
        if (status == PostingJdAnalysis.Status.SUCCEEDED) {
            jd.succeed(PostingJdAnalysis.JdStatus.OK, null);
        } else if (status == PostingJdAnalysis.Status.FAILED) {
            jd.fail("JD", "ERR");
        }
        return jd;
    }

    private void assertRejected(ErrorCode code) {
        assertThatThrownBy(() -> service.request(OWNER, POSTING))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode()).isEqualTo(code);
    }
}
