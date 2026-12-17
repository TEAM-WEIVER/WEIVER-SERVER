package com.weiver.jobposting.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PostingEditLockServiceTest {

    private static final long POSTING_ID = 10L;
    private static final int JD_VERSION = 2;

    @Mock private PostingAnalysisAttemptService attemptService;
    @Mock private PostingJdAnalysisRepository jdAnalyses;
    @Mock private PostingDocumentAnalysisRepository documentAnalyses;
    @Mock private PostingDocumentSubmissionRepository submissions;
    @InjectMocks private PostingEditLockService service;

    private final ApplicantJobPosting posting = ApplicantJobPosting.builder()
            .jobPostingId(POSTING_ID).publicId("p").jdVersion(JD_VERSION).build();

    /** 분석 단계 상태. 편집 잠금 행렬의 행이다. */
    enum Phase { NOT_STARTED, JD_REQUESTED, JD_FAILED, DOCUMENT_REQUESTED, DOCUMENT_FAILED, COMPLETED }

    static Stream<Arguments> matrix() {
        // 상태, 공고 수정 거절 코드(null=허용), 서류 편집 거절 코드(null=허용)
        return Stream.of(
                Arguments.of(Phase.NOT_STARTED, null, null),
                Arguments.of(Phase.JD_REQUESTED, ErrorCode.POSTING_ANALYSIS_IN_PROGRESS, ErrorCode.POSTING_ANALYSIS_IN_PROGRESS),
                Arguments.of(Phase.JD_FAILED, null, null),
                // JD 최초 성공이 있으면 서류 분석이 진행 중이어도 공고 수정은 JD 잠금이 우선이다(사용자 결정 2026-12-17).
                Arguments.of(Phase.DOCUMENT_REQUESTED, ErrorCode.POSTING_JD_LOCKED, ErrorCode.POSTING_ANALYSIS_IN_PROGRESS),
                Arguments.of(Phase.DOCUMENT_FAILED, ErrorCode.POSTING_JD_LOCKED, null),
                Arguments.of(Phase.COMPLETED, ErrorCode.POSTING_JD_LOCKED, ErrorCode.POSTING_DOCUMENTS_LOCKED));
    }

    @ParameterizedTest(name = "{0}: 공고 수정 {1}, 서류 편집 {2}")
    @MethodSource("matrix")
    @DisplayName("분석 상태마다 공고 수정과 서류 편집의 허용·거절이 정해진다")
    void lockMatrix(Phase phase, ErrorCode postingRejection, ErrorCode documentRejection) {
        // given
        arrange(phase);

        // when, then
        assertRejection(() -> service.requirePostingEditable(posting), postingRejection);
        assertRejection(() -> service.requireDocumentsEditable(posting), documentRejection);
    }

    @Test
    @DisplayName("과거 JD 버전의 요청 행은 진행 중으로 보지 않는다")
    void ignoresRequestedRowOfOldJdVersion() {
        // given: 현재 버전(2)의 JD 행은 없고, 과거 버전 행은 조회 대상이 아니다
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION)).willReturn(Optional.empty());
        given(attemptService.acceptedEventId(POSTING_ID, Stage.JD)).willReturn(Optional.empty());
        given(attemptService.acceptedEventId(POSTING_ID, Stage.DOCUMENT)).willReturn(Optional.empty());
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .willReturn(Optional.empty());

        // when
        var state = service.stateOf(posting);

        // then
        assertThat(state).isEqualTo(new PostingEditLockService.LockState(false, false, false));
    }

    @Test
    @DisplayName("최신 제출본이 아닌 제출본의 서류 요청 행은 진행 중으로 보지 않는다")
    void ignoresRequestedRowOfOlderSubmission() {
        // given: 최신 제출본은 2, 서류 요청 행은 제출본 1에만 있다
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION))
                .willReturn(Optional.of(jd(PostingJdAnalysis.Status.SUCCEEDED)));
        given(attemptService.acceptedEventId(POSTING_ID, Stage.JD)).willReturn(Optional.of("jd"));
        given(attemptService.acceptedEventId(POSTING_ID, Stage.DOCUMENT)).willReturn(Optional.empty());
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .willReturn(Optional.of(submission(2)));
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(POSTING_ID, JD_VERSION, 2))
                .willReturn(Optional.empty());

        // when
        var state = service.stateOf(posting);

        // then
        assertThat(state.inProgress()).isFalse();
        assertThat(state.jdSucceeded()).isTrue();
    }

    private void arrange(Phase phase) {
        PostingJdAnalysis jd = switch (phase) {
            case NOT_STARTED -> null;
            case JD_REQUESTED -> jd(PostingJdAnalysis.Status.REQUESTED);
            case JD_FAILED -> jd(PostingJdAnalysis.Status.FAILED);
            default -> jd(PostingJdAnalysis.Status.SUCCEEDED);
        };
        boolean jdSucceeded = jd != null && jd.getStatus() == PostingJdAnalysis.Status.SUCCEEDED;
        given(jdAnalyses.findByPosting_JobPostingIdAndJdVersion(POSTING_ID, JD_VERSION))
                .willReturn(Optional.ofNullable(jd));
        given(attemptService.acceptedEventId(POSTING_ID, Stage.JD))
                .willReturn(jdSucceeded ? Optional.of("jd") : Optional.empty());
        given(attemptService.acceptedEventId(POSTING_ID, Stage.DOCUMENT))
                .willReturn(phase == Phase.COMPLETED ? Optional.of("doc") : Optional.empty());

        PostingDocumentSubmission submission = submission(1);
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .willReturn(Optional.of(submission));
        PostingDocumentAnalysis document = null;
        if (jdSucceeded) {
            document = PostingDocumentAnalysis.request(submission, jd, "doc", OffsetDateTime.now());
            if (phase == Phase.DOCUMENT_FAILED) {
                document.markFailed("DOC", "ERR", null, null, OffsetDateTime.now());
            } else if (phase == Phase.COMPLETED) {
                document.markSucceeded("개발", "백엔드", "none", null, OffsetDateTime.now());
            }
        }
        given(documentAnalyses.findByJobPosting_JobPostingIdAndJdVersionAndSubmissionVersion(POSTING_ID, JD_VERSION, 1))
                .willReturn(Optional.ofNullable(document));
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

    private PostingDocumentSubmission submission(int version) {
        return PostingDocumentSubmission.submit(posting, version, Map.of(), "h" + version, null, OffsetDateTime.now());
    }

    private static void assertRejection(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode expected) {
        if (expected == null) {
            assertThatCode(call).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(call).isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getCode()).isEqualTo(expected);
        }
    }
}
