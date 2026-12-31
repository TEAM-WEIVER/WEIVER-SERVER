package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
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
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.ANALYSIS_IN_PROGRESS;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.JD_ANALYSIS_FAILED;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED;
import static com.weiver.jobposting.type.PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.COMPLETED;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.DOCUMENT_ANALYZING;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.DOCUMENT_FAILED;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.JD_ANALYZING;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.JD_FAILED;
import static com.weiver.jobposting.type.PostingAnalysisProgressStatus.NOT_STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;

/** 공고별 면접 준비 판정(최초 성공 1회 기준)의 상태 전환·안내·재시도·면접 가능 불변식을 Mockito로 검증한다. */
@ExtendWith(MockitoExtension.class)
class InterviewReadinessServiceTest {

    private static final String USER = "user";
    private static final String POSTING = "posting-a";
    private static final long POSTING_ID = 10L;
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-01T10:00:00+09:00");

    @Mock
    private ApplicantJobPostingService postingService;
    @Mock
    private PostingJdAnalysisRepository jdAnalyses;
    @Mock
    private PostingDocumentAnalysisRepository analyses;
    @Mock
    private PostingAnalysisAttemptRepository attempts;
    @InjectMocks
    private InterviewReadinessService service;

    private ApplicantJobPosting posting;
    /** 요청 순서대로 쌓인 JD·서류 분석 행. 리포지토리 대역이 이 목록으로 답한다. */
    private final List<PostingJdAnalysis> jdRows = new ArrayList<>();
    private final List<PostingDocumentAnalysis> documentRows = new ArrayList<>();
    private long nextDocumentId = 100L;

    @BeforeEach
    void setUp() {
        posting = ApplicantJobPosting.builder().jobPostingId(POSTING_ID).publicId(POSTING).jdVersion(1)
                .applicant(Applicant.builder().publicId(USER).build())
                .companyName("회사").positionName("직무").description("본문").build();
        // 공통 리포지토리 대역이다. 테스트마다 쓰는 것이 달라(잠금 오버로드는 소유권 조회를 안 함) lenient로 둔다.
        lenient().when(postingService.requireOwnedPosting(USER, POSTING)).thenReturn(posting);
        lenient().when(jdAnalyses.existsByPosting_JobPostingIdAndStatus(POSTING_ID, PostingJdAnalysis.Status.SUCCEEDED))
                .thenAnswer(invocation -> jdRows.stream()
                        .anyMatch(jd -> jd.getStatus() == PostingJdAnalysis.Status.SUCCEEDED));
        lenient().when(jdAnalyses.findFirstByPosting_JobPostingIdOrderByJdAnalysisIdDesc(POSTING_ID))
                .thenAnswer(invocation -> jdRows.isEmpty() ? Optional.empty() : Optional.of(jdRows.get(jdRows.size() - 1)));
        lenient().when(analyses.findFirstByJobPosting_JobPostingIdAndStatusOrderByFinishedAtAscDocumentAnalysisIdAsc(
                POSTING_ID, PostingDocumentAnalysisStatus.SUCCEEDED)).thenAnswer(invocation -> documentRows.stream()
                .filter(PostingDocumentAnalysis::isSucceeded)
                .min(Comparator.comparing(PostingDocumentAnalysis::getFinishedAt)
                        .thenComparing(PostingDocumentAnalysis::getDocumentAnalysisId))
                .map(Optional::of).orElse(Optional.empty()));
        lenient().when(analyses.findFirstByJobPosting_JobPostingIdOrderByDocumentAnalysisIdDesc(POSTING_ID))
                .thenAnswer(invocation -> documentRows.isEmpty()
                        ? Optional.empty() : Optional.of(documentRows.get(documentRows.size() - 1)));
    }

    // ===================== 상태 전환 표 =====================

    enum Jd { NONE, REQUESTED, FAILED, REJECTED_INSUFFICIENT, SUCCEEDED }

    enum Doc { NONE, REQUESTED, AI_FAILED, REJECTED_PORTFOLIO, REJECTED_JOB_ROLE, SUCCEEDED }

    static Stream<Arguments> transitions() {
        List<Arguments> cases = new ArrayList<>();
        for (Doc doc : Doc.values()) {
            // JD 성공이 없으면 서류 행과 관계없이 JD 단계로 판정한다.
            cases.add(Arguments.of(Jd.NONE, doc, NOT_STARTED, ANALYSIS_NOT_STARTED, false, false));
            cases.add(Arguments.of(Jd.REQUESTED, doc, JD_ANALYZING, ANALYSIS_IN_PROGRESS, false, false));
            cases.add(Arguments.of(Jd.FAILED, doc, JD_FAILED, JD_ANALYSIS_FAILED, true, false));
            cases.add(Arguments.of(Jd.REJECTED_INSUFFICIENT, doc, JD_FAILED, JD_CONTENT_INSUFFICIENT, true, false));
        }
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.NONE, NOT_STARTED, ANALYSIS_NOT_STARTED, false, false));
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.REQUESTED, DOCUMENT_ANALYZING, ANALYSIS_IN_PROGRESS, false, false));
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.AI_FAILED, DOCUMENT_FAILED, DOCUMENT_ANALYSIS_FAILED, true, false));
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.REJECTED_PORTFOLIO, DOCUMENT_FAILED, PORTFOLIO_NOT_ANALYZED, true, false));
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.REJECTED_JOB_ROLE, DOCUMENT_FAILED, JOB_ROLE_UNRESOLVED, true, false));
        cases.add(Arguments.of(Jd.SUCCEEDED, Doc.SUCCEEDED, COMPLETED, null, false, true));
        return cases.stream();
    }

    @ParameterizedTest(name = "JD {0} × 서류 {1} → {2}, guidance={3}, retryable={4}, available={5}")
    @MethodSource("transitions")
    @DisplayName("JD 단계 × 서류 단계의 모든 조합이 상태·안내·재시도·면접 가능 표와 같다")
    void evaluate_TransitionTable(Jd jdState, Doc docState, PostingAnalysisProgressStatus status,
                                  PostingAnalysisGuidanceType guidance, boolean retryable, boolean available) {
        // given
        if (jdState != Jd.NONE) {
            PostingJdAnalysis jd = jdRow(1);
            if (jdState == Jd.FAILED) {
                jd.fail("FETCH", "TIMEOUT");
            } else if (jdState == Jd.REJECTED_INSUFFICIENT) {
                jd.fail("RESULT_ACCEPTANCE", "JD_CONTENT_INSUFFICIENT");
            } else if (jdState == Jd.SUCCEEDED) {
                jd.succeed(JdStatus.OK, null);
            }
        }
        if (docState != Doc.NONE) {
            PostingDocumentAnalysis row = documentRow(1);
            switch (docState) {
                case AI_FAILED -> row.markFailed("ANALYZE", "MODEL_TIMEOUT", "pdf", null, NOW);
                case REJECTED_PORTFOLIO ->
                        row.rejectSuccess("PORTFOLIO_NOT_ANALYZED", "개발", "백엔드", "unavailable", "PDF_ENCRYPTED", NOW);
                case REJECTED_JOB_ROLE -> row.rejectSuccess("JOB_ROLE_UNRESOLVED", null, "백엔드", "pdf", null, NOW);
                case SUCCEEDED -> row.markSucceeded("개발", "백엔드", "pdf", null, NOW);
                default -> {
                }
            }
        }

        // when
        InterviewReadiness readiness = service.evaluate(USER, POSTING);

        // then
        assertThat(readiness.postingPublicId()).isEqualTo(POSTING);
        assertThat(readiness.analysisStatus()).isEqualTo(status);
        assertThat(readiness.guidance()).isEqualTo(guidance);
        assertThat(readiness.retryable()).isEqualTo(retryable);
        assertThat(readiness.available()).isEqualTo(available);
        assertInvariant(readiness);
    }

    // ===================== JD 단계 =====================

    @Test
    @DisplayName("JD 성공이 없으면 가장 최근 JD 행으로 판정한다(실패 뒤 새 요청은 분석 중, 요청 뒤 실패는 실패)")
    void evaluate_UsesLatestJdRowWithoutSuccess() {
        // given
        jdRow(1).fail("FETCH", "TIMEOUT");
        jdRow(2);

        // when
        InterviewReadiness analyzing = service.evaluate(USER, POSTING);
        jdRows.get(1).fail("FETCH", "TIMEOUT");
        InterviewReadiness failed = service.evaluate(USER, POSTING);

        // then
        assertThat(analyzing.analysisStatus()).isEqualTo(JD_ANALYZING);
        assertThat(analyzing.retryable()).isFalse();
        assertThat(failed.analysisStatus()).isEqualTo(JD_FAILED);
        assertThat(failed.retryable()).isTrue();
    }

    @Test
    @DisplayName("AI가 실패로 보낸 코드가 거절 사유와 같아도 서버가 거절한 행이 아니면 일반 JD 실패로 안내한다")
    void evaluate_AiFailureCodeIsNotInterpreted() {
        // given
        jdRow(1).fail("JD_ANALYSIS", "JD_CONTENT_INSUFFICIENT");

        // when & then
        assertThat(service.evaluate(USER, POSTING).guidance()).isEqualTo(JD_ANALYSIS_FAILED);
    }

    @Test
    @DisplayName("이전 JD 버전이 성공했으면 공고 수정으로 생긴 새 JD 요청이 진행 중·실패여도 JD 단계는 완료다")
    void evaluate_AnyJdSuccessCompletesJdStage() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        jdRow(2);
        documentRow(1).markSucceeded("개발", "백엔드", "pdf", null, NOW);

        // when
        InterviewReadiness whileRequested = service.evaluate(USER, POSTING);
        jdRows.get(1).fail("FETCH", "TIMEOUT");
        InterviewReadiness afterFailed = service.evaluate(USER, POSTING);

        // then
        assertThat(whileRequested.analysisStatus()).isEqualTo(COMPLETED);
        assertThat(whileRequested.available()).isTrue();
        assertThat(afterFailed).isEqualTo(whileRequested);
    }

    @Test
    @DisplayName("JD 성공 뒤 서류 요청 행이 없으면 진행 중이 아니라 NOT_STARTED다")
    void evaluate_NoDocumentRequestIsNotStarted() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);

        // when
        InterviewReadiness readiness = service.evaluate(USER, POSTING);

        // then
        assertThat(readiness.analysisStatus()).isEqualTo(NOT_STARTED);
        assertThat(readiness.guidance()).isEqualTo(ANALYSIS_NOT_STARTED);
        assertThat(readiness.retryable()).isFalse();
        assertInvariant(readiness);
    }

    // ===================== 서류 단계 =====================

    @Test
    @DisplayName("최초 성공 뒤 생긴 서류 요청(진행 중·실패·거절)은 판정을 바꾸지 않고 최초 성공 행의 ID·job·role을 쓴다")
    void evaluate_FirstSuccessWinsOverLaterRows() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        PostingDocumentAnalysis first = documentRow(1);
        first.markSucceeded("개발", "백엔드", "pdf", null, NOW);
        InterviewReadiness before = service.evaluate(USER, POSTING);

        // when
        PostingDocumentAnalysis later = documentRow(2);
        InterviewReadiness laterRequested = service.evaluate(USER, POSTING);
        later.rejectSuccess("JOB_ROLE_UNRESOLVED", null, "PM", "pdf", null, NOW.plusDays(1));
        InterviewReadiness laterRejected = service.evaluate(USER, POSTING);

        // then
        assertThat(before.analysisStatus()).isEqualTo(COMPLETED);
        assertThat(before.available()).isTrue();
        assertThat(before.documentAnalysisId()).isEqualTo(first.getDocumentAnalysisId());
        assertThat(before.job()).isEqualTo("개발");
        assertThat(before.role()).isEqualTo("백엔드");
        assertThat(laterRequested).isEqualTo(before);
        assertThat(laterRejected).isEqualTo(before);
    }

    @Test
    @DisplayName("성공이 없으면 가장 최근 서류 행으로 판정하고, 실패 뒤 새 요청은 진행 중, 그 성공은 완료다")
    void evaluate_RetryAfterDocumentFailure() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).rejectSuccess("PORTFOLIO_NOT_ANALYZED", "개발", "백엔드", "unavailable", null, NOW);
        InterviewReadiness failed = service.evaluate(USER, POSTING);

        // when
        PostingDocumentAnalysis retry = documentRow(2);
        InterviewReadiness analyzing = service.evaluate(USER, POSTING);
        retry.markSucceeded("기획", "PM", "pdf", null, NOW.plusHours(1));
        InterviewReadiness completed = service.evaluate(USER, POSTING);

        // then
        assertThat(failed.analysisStatus()).isEqualTo(DOCUMENT_FAILED);
        assertThat(failed.guidance()).isEqualTo(PORTFOLIO_NOT_ANALYZED);
        assertThat(failed.retryable()).isTrue();
        assertThat(analyzing.analysisStatus()).isEqualTo(DOCUMENT_ANALYZING);
        assertThat(analyzing.retryable()).isFalse();
        assertThat(completed.analysisStatus()).isEqualTo(COMPLETED);
        assertThat(completed.documentAnalysisId()).isEqualTo(retry.getDocumentAnalysisId());
        assertThat(completed.job()).isEqualTo("기획");
    }

    @Test
    @DisplayName("job·role 누락으로 거절된 행은 JOB_ROLE_UNRESOLVED·재시도 가능이고 행의 AI 원문 job·role을 내보내지 않는다")
    void evaluate_RejectedJobRoleHidesRawValues() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).rejectSuccess("JOB_ROLE_UNRESOLVED", null, "백엔드", "pdf", null, NOW);

        // when
        InterviewReadiness readiness = service.evaluate(USER, POSTING);

        // then
        assertThat(readiness.analysisStatus()).isEqualTo(DOCUMENT_FAILED);
        assertThat(readiness.guidance()).isEqualTo(JOB_ROLE_UNRESOLVED);
        assertThat(readiness.retryable()).isTrue();
        assertThat(readiness.available()).isFalse();
        assertThat(readiness.documentAnalysisId()).isNull();
        assertThat(readiness.job()).isNull();
        assertThat(readiness.role()).isNull();
    }

    @Test
    @DisplayName("AI 실패는 stage·code·portfolio_status=unavailable이어도 해석하지 않고 DOCUMENT_ANALYSIS_FAILED로 안내한다")
    void evaluate_AiFailureIsNotInterpreted() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).markFailed("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED", "unavailable", null, NOW);
        InterviewReadiness s3Failure = service.evaluate(USER, POSTING);
        documentRow(2).markFailed("RESULT_ACCEPTANCE_LIKE", "PORTFOLIO_NOT_ANALYZED", "unavailable", "PDF_ENCRYPTED", NOW);
        InterviewReadiness lookalike = service.evaluate(USER, POSTING);

        // then
        assertThat(s3Failure.guidance()).isEqualTo(DOCUMENT_ANALYSIS_FAILED);
        assertThat(lookalike.guidance()).isEqualTo(DOCUMENT_ANALYSIS_FAILED);
    }

    @Test
    @DisplayName("서버 거절 행의 사유 코드를 모르면 DOCUMENT_ANALYSIS_FAILED로 안내한다")
    void evaluate_UnknownRejectionCodeFallsBack() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).rejectSuccess("SOMETHING_ELSE", "개발", "백엔드", "pdf", null, NOW);

        // when
        InterviewReadiness readiness = service.evaluate(USER, POSTING);

        // then
        assertThat(readiness.analysisStatus()).isEqualTo(DOCUMENT_FAILED);
        assertThat(readiness.guidance()).isEqualTo(DOCUMENT_ANALYSIS_FAILED);
    }

    @Test
    @DisplayName("최초 성공 행에 job 또는 role이 없으면(방어) COMPLETED지만 면접 불가·JOB_ROLE_UNRESOLVED다")
    void evaluate_CompletedWithoutJobRoleIsBlocked() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).markSucceeded("개발", " ", "pdf", null, NOW);

        // when
        InterviewReadiness readiness = service.evaluate(USER, POSTING);

        // then
        assertThat(readiness.analysisStatus()).isEqualTo(COMPLETED);
        assertThat(readiness.available()).isFalse();
        assertThat(readiness.guidance()).isEqualTo(JOB_ROLE_UNRESOLVED);
        assertThat(readiness.retryable()).isFalse();
        assertInvariant(readiness);
    }

    // ===================== 잠금 트랜잭션용 오버로드 =====================

    @Test
    @DisplayName("잠긴 공고를 받는 오버로드는 소유권 조회 없이 같은 판정을 돌려준다")
    void evaluate_LockedPostingUsesSameJudgement() {
        // given
        jdRow(1).succeed(JdStatus.OK, null);
        documentRow(1).markSucceeded("개발", "백엔드", "pdf", null, NOW);

        // when
        InterviewReadiness byLocked = service.evaluate(posting);

        // then
        then(postingService).should(never()).requireOwnedPosting(anyString(), anyString());
        assertThat(byLocked).isEqualTo(service.evaluate(USER, POSTING));
        assertThat(byLocked.available()).isTrue();
    }

    @Test
    @DisplayName("잠긴 공고 오버로드도 막힌 상태를 같은 안내로 판정한다")
    void evaluate_LockedPostingBlockedSameAsIds() {
        // given
        jdRow(1).fail("FETCH", "TIMEOUT");

        // when / then
        assertThat(service.evaluate(posting)).isEqualTo(service.evaluate(USER, POSTING));
        assertThat(service.evaluate(posting).guidance()).isEqualTo(JD_ANALYSIS_FAILED);
    }

    // ===================== 준비 =====================

    /** available이면 ID·job·role이 모두 있고, COMPLETED가 아니면 셋 다 없다. */
    private static void assertInvariant(InterviewReadiness readiness) {
        if (readiness.available()) {
            assertThat(readiness.documentAnalysisId()).isNotNull();
            assertThat(readiness.job()).isNotBlank();
            assertThat(readiness.role()).isNotBlank();
            assertThat(readiness.guidance()).isNull();
        } else {
            assertThat(readiness.guidance()).isNotNull();
        }
        if (readiness.analysisStatus() != COMPLETED) {
            assertThat(readiness.documentAnalysisId()).isNull();
            assertThat(readiness.job()).isNull();
            assertThat(readiness.role()).isNull();
        }
    }

    private PostingJdAnalysis jdRow(int jdVersion) {
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, jdVersion, "jd-event-" + jdVersion, NOW);
        jdRows.add(jd);
        return jd;
    }

    /** 새 REQUESTED 서류 행. PK는 만든 순서대로 커진다. */
    private PostingDocumentAnalysis documentRow(int submissionVersion) {
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, 1, "jd-for-request", NOW);
        jd.succeed(JdStatus.OK, null);
        PostingDocumentSubmission submission = PostingDocumentSubmission.submit(posting, submissionVersion,
                Map.of(), "hash-" + submissionVersion, "portfolios/a.pdf", NOW);
        PostingDocumentAnalysis row = PostingDocumentAnalysis.request(submission, jd, "request-" + nextDocumentId, NOW);
        ReflectionTestUtils.setField(row, "documentAnalysisId", nextDocumentId++);
        documentRows.add(row);
        return row;
    }
}
