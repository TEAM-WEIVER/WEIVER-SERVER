package com.weiver.jobposting.domain;

import com.weiver.jobposting.type.PostingDocumentAnalysisStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostingDocumentAnalysisTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-13T10:00:00+09:00");

    @Test
    @DisplayName("제출본의 공고·제출 버전과 성공한 JD 버전으로 REQUESTED 행을 만들고 요청 ID로 회신을 대조한다")
    void requestsCombination() {
        ApplicantJobPosting posting = ApplicantJobPosting.builder().publicId("posting-a").build();
        PostingJdAnalysis jd = succeededJd(posting, 3);
        PostingDocumentAnalysis analysis = PostingDocumentAnalysis.request(submission(posting, 2), jd, "event-1", NOW);

        assertThat(analysis.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.REQUESTED);
        assertThat(analysis.getJobPosting()).isSameAs(posting);
        assertThat(analysis.getJdVersion()).isEqualTo(3);
        assertThat(analysis.getJdAnalysis()).isSameAs(jd);
        assertThat(analysis.getSubmissionVersion()).isEqualTo(2);
        assertThat(analysis.getDeadlineAt()).isNull();
        assertThat(analysis.isResultOf("event-1")).isTrue();
        assertThat(analysis.isResultOf("event-2")).isFalse();
        assertThat(analysis.matches("posting-a", 3, 2)).isTrue();
        assertThat(analysis.matches("posting-a", 2, 2)).isFalse();
        assertThat(analysis.matches("posting-b", 3, 2)).isFalse();
    }

    @Test
    @DisplayName("성공 회신은 직무와 PDF 상태를 원문 그대로 남기고 다시 바꿀 수 없다")
    void marksSucceededOnce() {
        PostingDocumentAnalysis analysis = requested();

        analysis.markSucceeded("DEVELOPER", "BACKEND", "pdf", null, NOW);

        assertThat(analysis.isSucceeded()).isTrue();
        assertThat(analysis.getJob()).isEqualTo("DEVELOPER");
        assertThat(analysis.getRole()).isEqualTo("BACKEND");
        assertThat(analysis.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(analysis.getFinishedAt()).isEqualTo(NOW);
        assertThatThrownBy(() -> analysis.markFailed("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED", "unavailable", null, NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("실패 회신은 오류 단계·코드를 원문 그대로 남기고 다시 바꿀 수 없다")
    void marksFailedOnce() {
        PostingDocumentAnalysis analysis = requested();

        analysis.markFailed("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED", "unavailable", null, NOW);

        assertThat(analysis.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(analysis.getErrorStage()).isEqualTo("PORTFOLIO_DOWNLOAD");
        assertThat(analysis.getErrorCode()).isEqualTo("S3_ACCESS_DENIED");
        assertThat(analysis.getJob()).isNull();
        assertThatThrownBy(() -> analysis.markSucceeded("DEVELOPER", "BACKEND", "pdf", null, NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("서버가 성공 회신을 거절하면 FAILED·RESULT_ACCEPTANCE·사유 코드로 두고 AI 원문을 보존하며 다시 바꿀 수 없다")
    void rejectsSuccessOnce() {
        PostingDocumentAnalysis analysis = requested();

        analysis.rejectSuccess("JOB_ROLE_UNRESOLVED", null, "BACKEND", "pdf", null, NOW);

        assertThat(analysis.getStatus()).isEqualTo(PostingDocumentAnalysisStatus.FAILED);
        assertThat(analysis.isSucceeded()).isFalse();
        assertThat(analysis.isRejectedOnAcceptance()).isTrue();
        assertThat(analysis.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(analysis.getErrorCode()).isEqualTo("JOB_ROLE_UNRESOLVED");
        assertThat(analysis.getJob()).isNull();
        assertThat(analysis.getRole()).isEqualTo("BACKEND");
        assertThat(analysis.getPortfolioStatus()).isEqualTo("pdf");
        assertThat(analysis.getPortfolioIssue()).isNull();
        assertThat(analysis.getFinishedAt()).isEqualTo(NOW);
        assertThatThrownBy(() -> analysis.markSucceeded("DEVELOPER", "BACKEND", "pdf", null, NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> analysis.rejectSuccess("PORTFOLIO_NOT_ANALYZED", null, null, null, null, NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("성공한 행은 거절로 바꿀 수 없고, AI 실패 행은 서버 거절로 보지 않는다")
    void rejectSuccessRequiresRequested() {
        PostingDocumentAnalysis succeeded = requested();
        succeeded.markSucceeded("DEVELOPER", "BACKEND", "pdf", null, NOW);
        PostingDocumentAnalysis failed = requested();
        failed.markFailed("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED", "unavailable", null, NOW);

        assertThatThrownBy(() -> succeeded.rejectSuccess("JOB_ROLE_UNRESOLVED", null, null, "pdf", null, NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThat(succeeded.isSucceeded()).isTrue();
        assertThat(failed.isRejectedOnAcceptance()).isFalse();
        assertThat(requested().isRejectedOnAcceptance()).isFalse();
    }

    @Test
    @DisplayName("버전은 1 이상이어야 한다")
    void rejectsNonPositiveVersions() {
        ApplicantJobPosting posting = ApplicantJobPosting.builder().publicId("posting-a").build();
        assertThatThrownBy(() -> submission(posting, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PostingDocumentAnalysis.request(submission(posting, 1), succeededJd(posting, 0),
                "event", NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("JD 분석이 성공하지 않았거나 다른 공고의 JD면 요청 행을 만들지 않는다")
    void requiresSucceededJdOfSamePosting() {
        ApplicantJobPosting posting = ApplicantJobPosting.builder().jobPostingId(1L).publicId("posting-a").build();
        ApplicantJobPosting other = ApplicantJobPosting.builder().jobPostingId(2L).publicId("posting-b").build();
        PostingJdAnalysis requested = new PostingJdAnalysis(posting, 1, "jd-event", NOW);
        PostingJdAnalysis failed = new PostingJdAnalysis(posting, 1, "jd-event", NOW);
        failed.fail("JD", "INVALID");

        assertThatThrownBy(() -> PostingDocumentAnalysis.request(submission(posting, 1), requested, "event", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PostingDocumentAnalysis.request(submission(posting, 1), failed, "event", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PostingDocumentAnalysis.request(submission(posting, 1), succeededJd(other, 1),
                "event", NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThat(PostingDocumentAnalysis.request(submission(posting, 1),
                succeededJd(ApplicantJobPosting.builder().jobPostingId(1L).build(), 1), "event", NOW).getJdVersion())
                .isEqualTo(1);
    }

    private PostingDocumentAnalysis requested() {
        ApplicantJobPosting posting = ApplicantJobPosting.builder().publicId("posting-a").build();
        return PostingDocumentAnalysis.request(submission(posting, 1), succeededJd(posting, 1), "event-1", NOW);
    }

    private PostingJdAnalysis succeededJd(ApplicantJobPosting posting, int jdVersion) {
        PostingJdAnalysis jd = new PostingJdAnalysis(posting, jdVersion, "jd-event-" + jdVersion, NOW);
        jd.succeed(PostingJdAnalysis.JdStatus.INSUFFICIENT, null);
        return jd;
    }

    private PostingDocumentSubmission submission(ApplicantJobPosting posting, int version) {
        return PostingDocumentSubmission.submit(posting, version, Map.of("essay", "x"), "hash", null, NOW);
    }
}
