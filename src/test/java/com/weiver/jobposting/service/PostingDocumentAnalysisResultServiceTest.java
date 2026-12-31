package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Failure;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Outcome;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;

/**
 * 완료 회신 처리 순서(잠금 → event_id → 공고 → 버전 → 현재 조합 → REQUESTED → 기존 성공 → 반영)와 성공 인정 조건을
 * Mockito로 검증한다. 실제 잠금·여러 공고·유일 제약은 통합 테스트가 본다.
 */
@ExtendWith(MockitoExtension.class)
class PostingDocumentAnalysisResultServiceTest {

    private static final long APPLICANT_ID = 1L;
    private static final long POSTING_ID = 10L;
    private static final String POSTING = "posting-a";
    private static final String REQUEST = "request-event-id";
    private static final String PDF_KEY = "portfolios/a.pdf";
    private static final OffsetDateTime REQUESTED_AT = OffsetDateTime.parse("2026-12-01T10:00:00+09:00");

    @Mock
    private ApplicantJobPostingRepository postings;
    @Mock
    private PostingDocumentSubmissionRepository submissions;
    @Mock
    private PostingDocumentAnalysisRepository analyses;
    @Mock
    private PostingAnalysisAttemptRepository attempts;
    @InjectMocks
    private PostingDocumentAnalysisResultService service;

    private ApplicantJobPosting posting;
    private PostingJdAnalysis jd;
    /** posting-a의 요청 행 전부. 기존 성공 조회 대역이 이 목록을 본다. */
    private final List<PostingDocumentAnalysis> rowsOfPosting = new ArrayList<>();
    private PostingDocumentAnalysis row;

    @BeforeEach
    void setUp() {
        posting = ApplicantJobPosting.builder().jobPostingId(POSTING_ID).publicId(POSTING).jdVersion(2)
                .companyName("회사").positionName("직무").description("본문").build();
        jd = succeededJd(posting, 2);
        // 공통 대역이다. 무시 경로 테스트는 일부를 부르지 않거나 다른 인자로 부르므로 lenient로 둔다.
        lenient().when(postings.findForAnalysisUpdate(POSTING, APPLICANT_ID)).thenReturn(Optional.of(posting));
        lenient().when(analyses.findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
                POSTING_ID, PostingDocumentAnalysisStatus.SUCCEEDED)).thenAnswer(invocation -> rowsOfPosting.stream()
                .filter(PostingDocumentAnalysis::isSucceeded)
                .min(Comparator.comparing(PostingDocumentAnalysis::getFinishedAt))
                .map(Optional::of).orElse(Optional.empty()));
        row = latestRow(3, REQUEST, PDF_KEY);
    }

    // ===================== 반영 =====================

    @Test
    @DisplayName("첨부 PDF를 쓴(pdf, issue 없음) 성공 회신은 job·role·portfolio 값과 완료 시각을 원문 그대로 저장한다")
    void complete_StoresSuccess() {
        // given
        OffsetDateTime before = OffsetDateTime.now();

        // when
        service.complete(REQUEST, success("개발", "백엔드", "pdf", null));

        // then
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(row.getJob()).isEqualTo("개발");
        assertThat(row.getRole()).isEqualTo("백엔드");
        assertThat(row.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(row.getPortfolioIssue()).isNull();
        assertThat(row.getErrorStage()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getFinishedAt()).isAfterOrEqualTo(before);
    }

    @Test
    @DisplayName("AI 실패 회신은 error_stage·error_code·portfolio 값을 원문 그대로 저장한다")
    void complete_StoresFailure() {
        // when
        service.complete(REQUEST, failure("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED", "unavailable", null));

        // then
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(row.getErrorStage()).isEqualTo("PORTFOLIO_DOWNLOAD");
        assertThat(row.getErrorCode()).isEqualTo("S3_ACCESS_DENIED");
        assertThat(row.getPortfolioStatus()).isEqualTo("unavailable");
        assertThat(row.isRejectedOnAcceptance()).isFalse();
        assertThat(row.getJob()).isNull();
        assertThat(row.getFinishedAt()).isNotNull();
    }

    @Test
    @DisplayName("서류 회신의 jd_status가 INSUFFICIENT여도 판정에 쓰지 않고 인정 조건을 갖춘 성공 회신을 저장한다")
    void complete_StoresSuccessWithInsufficientJd() {
        // when
        service.complete(REQUEST, new PostingDocumentAnalysisCompletedData(APPLICANT_ID, POSTING, 2, 3,
                Outcome.SUCCEEDED, null, JdStatus.INSUFFICIENT, "개발", "백엔드", "pdf", null));

        // then
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(row.getJob()).isEqualTo("개발");
    }

    // ===================== 성공 인정 조건 =====================

    static Stream<Arguments> missingJobOrRole() {
        return Stream.of(Arguments.of(null, "백엔드"), Arguments.of("개발", null), Arguments.of(null, null),
                Arguments.of(" ", "백엔드"), Arguments.of("개발", ""));
    }

    @ParameterizedTest(name = "job={0}, role={1}")
    @MethodSource("missingJobOrRole")
    @DisplayName("job 또는 role이 비어 있는 성공 회신은 FAILED·RESULT_ACCEPTANCE/JOB_ROLE_UNRESOLVED로 두고 AI 원문을 보존한다")
    void complete_RejectsMissingJobOrRole(String job, String role) {
        // when
        service.complete(REQUEST, success(job, role, "pdf", null));

        // then
        assertRejected(row, "JOB_ROLE_UNRESOLVED");
        assertThat(row.getJob()).isEqualTo(job);
        assertThat(row.getRole()).isEqualTo(role);
        assertThat(row.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(row.getPortfolioIssue()).isNull();
    }

    static Stream<Arguments> attachedButNotAnalyzed() {
        return Stream.of(Arguments.of("unavailable", null), Arguments.of("unavailable", "PDF_ENCRYPTED"),
                Arguments.of("none", null), Arguments.of(null, null), Arguments.of("pdf", "PDF_ENCRYPTED"),
                Arguments.of("PDF", null), Arguments.of("image", null));
    }

    @ParameterizedTest(name = "portfolio_status={0}, portfolio_issue={1}")
    @MethodSource("attachedButNotAnalyzed")
    @DisplayName("PDF를 첨부한 제출본인데 pdf·issue 없음이 아니면 PORTFOLIO_NOT_ANALYZED로 거절하고 원문을 보존한다")
    void complete_RejectsAttachedPortfolioNotAnalyzed(String portfolioStatus, String portfolioIssue) {
        // when
        service.complete(REQUEST, success("개발", "백엔드", portfolioStatus, portfolioIssue));

        // then
        assertRejected(row, "PORTFOLIO_NOT_ANALYZED");
        assertThat(row.getJob()).isEqualTo("개발");
        assertThat(row.getRole()).isEqualTo("백엔드");
        assertThat(row.getPortfolioStatus()).isEqualTo(portfolioStatus);
        assertThat(row.getPortfolioIssue()).isEqualTo(portfolioIssue);
    }

    static Stream<Arguments> notAttachedButNotNone() {
        return Stream.of(Arguments.of("pdf", null), Arguments.of("unavailable", null), Arguments.of(null, null));
    }

    @ParameterizedTest(name = "portfolio_status={0}")
    @MethodSource("notAttachedButNotNone")
    @DisplayName("PDF 없는 제출본인데 none이 아니면 PORTFOLIO_NOT_ANALYZED로 거절한다(현재 #211 제출은 PDF 필수라 단위로만 확인)")
    void complete_RejectsNotAttachedButNotNone(String portfolioStatus, String portfolioIssue) {
        // given
        PostingDocumentAnalysis noPdf = latestRow(4, "no-pdf", null);

        // when
        service.complete("no-pdf", success(4, "개발", "백엔드", portfolioStatus, portfolioIssue));

        // then
        assertRejected(noPdf, "PORTFOLIO_NOT_ANALYZED");
    }

    @Test
    @DisplayName("PDF 없는 제출본에 none으로 온 성공 회신은 인정한다")
    void complete_AcceptsNoneWithoutAttachment() {
        // given
        PostingDocumentAnalysis noPdf = latestRow(4, "no-pdf", null);

        // when
        service.complete("no-pdf", success(4, "개발", "백엔드", "none", null));

        // then
        assertThat(noPdf.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(noPdf.getPortfolioStatus()).isEqualTo("none");
    }

    @Test
    @DisplayName("포트폴리오와 job·role 사유가 겹치면 PORTFOLIO_NOT_ANALYZED로 거절한다")
    void complete_PortfolioReasonWinsWhenBothFail() {
        // when
        service.complete(REQUEST, success(null, null, "unavailable", "PDF_ENCRYPTED"));

        // then
        assertRejected(row, "PORTFOLIO_NOT_ANALYZED");
        assertThat(row.getJob()).isNull();
        assertThat(row.getRole()).isNull();
    }

    // ===================== 최초 성공 1회 =====================

    @Test
    @DisplayName("공고에 이미 성공이 있으면 다른 행에 늦게 온 성공·실패 회신을 무시하고, 늦은 행은 REQUESTED로 둔다")
    void complete_IgnoresLateRepliesAfterSuccess() {
        // given: 제출본 3으로 성공한 뒤 재제출해 (2,4) 요청이 생겼다
        service.complete(REQUEST, success("개발", "백엔드", "pdf", null));
        OffsetDateTime finishedAt = row.getFinishedAt();
        PostingDocumentAnalysis late = latestRow(4, "late-request", PDF_KEY);

        // when
        service.complete("late-request", success(4, "기획", "PM", "pdf", null));
        service.complete("late-request", failure(4, "ANALYZE", "MODEL_TIMEOUT", "pdf", null));

        // then
        assertRequested(late);
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(row.getJob()).isEqualTo("개발");
        assertThat(row.getRole()).isEqualTo("백엔드");
        assertThat(row.getFinishedAt()).isEqualTo(finishedAt);
    }

    @Test
    @DisplayName("실패한 뒤 새 제출본으로 온 성공 회신은 인정한다(실패는 횟수에 들지 않는다)")
    void complete_AcceptsSuccessAfterFailedAttempt() {
        // given
        service.complete(REQUEST, success(null, "백엔드", "pdf", null));
        PostingDocumentAnalysis retry = latestRow(4, "retry-request", PDF_KEY);

        // when
        service.complete("retry-request", success(4, "개발", "백엔드", "pdf", null));

        // then
        assertRejected(row, "JOB_ROLE_UNRESOLVED");
        assertThat(retry.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(retry.getJob()).isEqualTo("개발");
    }

    @Test
    @DisplayName("같은 완료 이벤트를 두 번 받으면 두 번째는 아무것도 바꾸지 않고 예외도 없다")
    void complete_IgnoresDuplicate() {
        // given
        PostingDocumentAnalysisCompletedData data = success("개발", "백엔드", "pdf", null);
        service.complete(REQUEST, data);
        OffsetDateTime finishedAt = row.getFinishedAt();

        // when / then
        assertThatCode(() -> service.complete(REQUEST, data)).doesNotThrowAnyException();
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(row.getFinishedAt()).isEqualTo(finishedAt);
    }

    @Test
    @DisplayName("같은 행에 성공 뒤 온 실패 회신은 성공 결과를 덮지 않는다")
    void complete_IgnoresFailureAfterSuccess() {
        // given
        service.complete(REQUEST, success("개발", "백엔드", "pdf", null));

        // when
        service.complete(REQUEST, failure("ANALYZE", "MODEL_TIMEOUT", "none", null));

        // then
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.SUCCEEDED);
        assertThat(row.getJob()).isEqualTo("개발");
        assertThat(row.getErrorStage()).isNull();
        assertThat(row.getPortfolioStatus()).isEqualTo("pdf");
    }

    @Test
    @DisplayName("같은 행에 실패(AI 실패, 서버 거절) 뒤 온 성공 회신은 실패 결과를 덮지 않는다")
    void complete_IgnoresSuccessAfterFailure() {
        // given
        service.complete(REQUEST, failure("ANALYZE", "MODEL_TIMEOUT", "none", null));
        PostingDocumentAnalysis rejected = latestRow(4, "rejected", PDF_KEY);
        service.complete("rejected", success(4, "개발", "백엔드", "unavailable", null));

        // when
        service.complete("rejected", success(4, "개발", "백엔드", "pdf", null));

        // then
        assertThat(row.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(row.getErrorCode()).isEqualTo("MODEL_TIMEOUT");
        assertThat(row.getJob()).isNull();
        assertRejected(rejected, "PORTFOLIO_NOT_ANALYZED");
        assertThat(rejected.getPortfolioStatus()).isEqualTo("unavailable");
    }

    // ===================== 무시 =====================

    @Test
    @DisplayName("correlation_id로 찾은 행이 없으면 ANALYSIS_NOT_FOUND로 무시한다")
    void complete_IgnoresUnknownCorrelationId() {
        // when
        assertThatCode(() -> service.complete("someone-else", success("개발", "백엔드", "pdf", null)))
                .doesNotThrowAnyException();

        // then
        assertRequested(row);
        then(submissions).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("correlation_id가 다른 공고의 행이면 POSTING_MISMATCH로 무시하고 두 공고 모두 바꾸지 않는다")
    void complete_IgnoresRowOfOtherPosting() {
        // given
        ApplicantJobPosting other = ApplicantJobPosting.builder().jobPostingId(20L).publicId("posting-b").jdVersion(2)
                .build();
        PostingDocumentAnalysis otherRow = PostingDocumentAnalysis.request(
                PostingDocumentSubmission.submit(other, 3, Map.of(), "hash", PDF_KEY, REQUESTED_AT),
                succeededJd(other, 2), "other-request", REQUESTED_AT);
        given(analyses.findByEventId("other-request")).willReturn(Optional.of(otherRow));

        // when: posting-a를 가리키지만 posting-b 요청 ID인 회신
        service.complete("other-request", success("개발", "백엔드", "pdf", null));

        // then
        assertRequested(row);
        assertRequested(otherRow);
        then(submissions).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("회신 버전이 요청 행 버전과 다르면 REQUEST_MISMATCH로 무시한다")
    void complete_IgnoresVersionMismatch() {
        // when
        service.complete(REQUEST, new PostingDocumentAnalysisCompletedData(APPLICANT_ID, POSTING, 2, 2,
                Outcome.SUCCEEDED, null, JdStatus.OK, "개발", "백엔드", "pdf", null));
        service.complete(REQUEST, new PostingDocumentAnalysisCompletedData(APPLICANT_ID, POSTING, 1, 3,
                Outcome.SUCCEEDED, null, JdStatus.OK, "개발", "백엔드", "pdf", null));

        // then
        assertRequested(row);
        then(submissions).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("applicant_id가 공고 소유자가 아니면(잠금 조회 결과 없음) 아무것도 조회·반영하지 않는다")
    void complete_IgnoresOtherOwner() {
        // when
        service.complete(REQUEST, new PostingDocumentAnalysisCompletedData(99L, POSTING, 2, 3, Outcome.SUCCEEDED,
                null, JdStatus.OK, "개발", "백엔드", "pdf", null));

        // then
        assertRequested(row);
        then(submissions).shouldHaveNoInteractions();
        then(analyses).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("공고가 수정돼 JD 버전이 올라간 뒤의 이전 JD 버전 회신은 과거 행에도 기록하지 않는다")
    void complete_IgnoresOldJdVersion() {
        // given
        posting.update("회사", "직무", "바뀐 본문", null);

        // when
        service.complete(REQUEST, success("개발", "백엔드", "pdf", null));

        // then
        assertThat(posting.getJdVersion()).isEqualTo(3);
        assertRequested(row);
        then(analyses).should(never())
                .findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(anyLong(), any());
    }

    @Test
    @DisplayName("재제출로 제출 버전이 올라간 뒤의 이전 제출 버전 회신은 과거 행에도 기록하지 않는다")
    void complete_IgnoresOldSubmissionVersion() {
        // given
        PostingDocumentSubmission newer = PostingDocumentSubmission.submit(posting, 4, Map.of(), "h4", PDF_KEY,
                REQUESTED_AT);
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .willReturn(Optional.of(newer));

        // when
        service.complete(REQUEST, success("개발", "백엔드", "pdf", null));

        // then
        assertRequested(row);
        then(analyses).should(never())
                .findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(anyLong(), any());
    }

    @Test
    @DisplayName("제출본이 없으면 반영하지 않고 예외도 내지 않는다")
    void complete_IgnoresMissingSubmission() {
        // given
        given(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .willReturn(Optional.empty());

        // when / then
        assertThatCode(() -> service.complete(REQUEST, success("개발", "백엔드", "pdf", null)))
                .doesNotThrowAnyException();
        assertRequested(row);
    }

    @Test
    @DisplayName("무시하는 경로에서는 예외를 내지 않는다(리스너가 ack한다)")
    void complete_NeverThrowsOnIgnoredPaths() {
        // given
        given(analyses.findByEventId(anyString())).willReturn(Optional.empty());
        given(analyses.findByEventId(REQUEST)).willReturn(Optional.of(row));

        // when / then
        assertThatCode(() -> {
            service.complete("missing", success("개발", "백엔드", "pdf", null));
            service.complete(REQUEST, success("개발", "백엔드", "pdf", null));
            service.complete(REQUEST, success("개발", "백엔드", "pdf", null));
            service.complete(REQUEST, failure("ANALYZE", "MODEL_TIMEOUT", null, null));
        }).doesNotThrowAnyException();
    }

    // ===================== 준비 =====================

    private static void assertRequested(PostingDocumentAnalysis analysis) {
        assertThat(analysis.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.REQUESTED);
        assertThat(analysis.getJob()).isNull();
        assertThat(analysis.getRole()).isNull();
        assertThat(analysis.getErrorStage()).isNull();
        assertThat(analysis.getPortfolioStatus()).isNull();
        assertThat(analysis.getFinishedAt()).isNull();
    }

    private static void assertRejected(PostingDocumentAnalysis analysis, String reason) {
        assertThat(analysis.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(analysis.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(analysis.getErrorCode()).isEqualTo(reason);
        assertThat(analysis.getFinishedAt()).isNotNull();
    }

    /**
     * (JD 2, submissionVersion) 요청 행을 만들고, 그 제출본을 최신으로, 행을 event_id로 찾히게 한다.
     * 마지막에 부른 행의 제출본이 최신 제출본이다.
     */
    private PostingDocumentAnalysis latestRow(int submissionVersion, String eventId, String portfolioKey) {
        PostingDocumentSubmission submission = PostingDocumentSubmission.submit(
                posting, submissionVersion, Map.of(), "hash-" + submissionVersion, portfolioKey, REQUESTED_AT);
        PostingDocumentAnalysis analysis = PostingDocumentAnalysis.request(submission, jd, eventId, REQUESTED_AT);
        lenient().when(submissions.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(POSTING_ID))
                .thenReturn(Optional.of(submission));
        lenient().when(analyses.findByEventId(eventId)).thenReturn(Optional.of(analysis));
        rowsOfPosting.add(analysis);
        return analysis;
    }

    private static PostingJdAnalysis succeededJd(ApplicantJobPosting posting, int jdVersion) {
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, jdVersion, "jd-" + jdVersion, REQUESTED_AT);
        jd.succeed(JdStatus.OK, null);
        return jd;
    }

    private static PostingDocumentAnalysisCompletedData success(String job, String role, String portfolioStatus,
                                                                String portfolioIssue) {
        return success(3, job, role, portfolioStatus, portfolioIssue);
    }

    private static PostingDocumentAnalysisCompletedData success(int submissionVersion, String job, String role,
                                                                String portfolioStatus, String portfolioIssue) {
        return new PostingDocumentAnalysisCompletedData(APPLICANT_ID, POSTING, 2, submissionVersion,
                Outcome.SUCCEEDED, null, JdStatus.OK, job, role, portfolioStatus, portfolioIssue);
    }

    private static PostingDocumentAnalysisCompletedData failure(String stage, String code, String portfolioStatus,
                                                                String portfolioIssue) {
        return failure(3, stage, code, portfolioStatus, portfolioIssue);
    }

    private static PostingDocumentAnalysisCompletedData failure(int submissionVersion, String stage, String code,
                                                                String portfolioStatus, String portfolioIssue) {
        return new PostingDocumentAnalysisCompletedData(APPLICANT_ID, POSTING, 2, submissionVersion, Outcome.FAILED,
                new Failure(stage, code), null, null, null, portfolioStatus, portfolioIssue);
    }
}
