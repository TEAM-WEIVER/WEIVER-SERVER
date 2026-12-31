package com.weiver.jobposting.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class PostingJdAnalysisServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ApplicantJobPostingRepository postings = mock(ApplicantJobPostingRepository.class);
    private final PostingJdAnalysisRepository analyses = mock(PostingJdAnalysisRepository.class);
    private final ApplicantJobPostingService owner = mock(ApplicantJobPostingService.class);
    private final PostingDocumentAnalysisRequestService documentRequests = mock(PostingDocumentAnalysisRequestService.class);
    private final PostingAnalysisAttemptRepository attempts = mock(PostingAnalysisAttemptRepository.class);
    private final PostingJdAnalysisService service = new PostingJdAnalysisService(
            postings, analyses, mock(PostingAnalysisPublishHelper.class), owner, documentRequests, attempts,
            mock(PostingAnalysisAttemptService.class));
    private final PostingJdAnalysisCompletedHandler handler = new PostingJdAnalysisCompletedHandler(mapper, service);
    private final ApplicantJobPosting posting = ApplicantJobPosting.builder()
            .jobPostingId(10L).publicId("p").jdVersion(2).build();

    @Test
    void existingPostingWithoutRequest() {
        given(owner.requireOwnedPosting("user", "p")).willReturn(posting);
        var response = service.get("user", "p");
        assertThat(response.jdVersion()).isEqualTo(2);
        assertThat(response.status()).isEqualTo("NOT_REQUESTED");
        assertThat(response.result()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"other", "missing"})
    void rejectsForeignOrMissingPosting(String publicId) {
        given(postings.findForAnalysisUpdate(publicId, 1L)).willReturn(Optional.empty());
        handler.handle(success(publicId, 2, "current"));
        verifyNoInteractions(analyses);
    }

    @Test
    void onlyCurrentRequestCanFinish() {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        handler.handle(success("p", 1, "current"));
        handler.handle(success("p", 2, "old"));
        assertThat(row.getStatus()).isEqualTo(PostingJdAnalysis.Status.REQUESTED);
        handler.handle(success("p", 2, "current"));
        assertThat(row.getStatus()).isEqualTo(PostingJdAnalysis.Status.SUCCEEDED);
        assertThat(row.getJdStatus()).isEqualTo(PostingJdAnalysis.JdStatus.OK);
        var finished = row.getFinishedAt();
        handler.handle(success("p", 2, "current"));
        assertThat(row.getFinishedAt()).isEqualTo(finished);
    }

    @Test
    @DisplayName("INSUFFICIENT 성공 회신은 실패로 거절해 서류 분석을 잇지 않고, 공고 본문 없이 사유를 경고로 남긴다")
    void rejectsInsufficientSuccess() throws Exception {
        var detailed = ApplicantJobPosting.builder().jobPostingId(10L).publicId("p").jdVersion(2)
                .description("비공개 공고 본문").build();
        var row = new PostingJdAnalysis(detailed, 2, "current", OffsetDateTime.now());
        var attempt = PostingAnalysisAttempt.first(row, submission(3));
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(detailed));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        given(attempts.findByEventId("current")).willReturn(Optional.of(attempt));

        Logger logger = (Logger) LoggerFactory.getLogger(PostingJdAnalysisService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            handler.handle(EventEnvelope.result(handler.support(), mapper.readTree("""
                    {"applicant_id":1,"posting_public_id":"p","outcome":"SUCCEEDED","jd_status":"INSUFFICIENT"}
                    """), "reply", "current"));
        } finally {
            logger.detachAppender(logs);
        }

        assertThat(row.getStatus()).isEqualTo(PostingJdAnalysis.Status.FAILED);
        assertThat(row.getErrorStage()).isEqualTo("RESULT_ACCEPTANCE");
        assertThat(row.getErrorCode()).isEqualTo("JD_CONTENT_INSUFFICIENT");
        assertThat(row.getJdStatus()).isNull();
        assertThat(attempt.isFailed()).isTrue();
        assertThat(attempt.isAcceptedSuccess()).isFalse();
        then(documentRequests).shouldHaveNoInteractions();
        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .contains("postingPublicId=p", "jdVersion=2", "reason=JD_CONTENT_INSUFFICIENT")
                    .doesNotContain("비공개 공고 본문");
        });
    }

    @Test
    void storesFailureWithoutResult() throws Exception {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        handler.handle(EventEnvelope.result(handler.support(), mapper.readTree("""
                {"applicant_id":1,"posting_public_id":"p","outcome":"FAILED","error":{"stage":"JD","code":"INVALID"}}
                """), "reply", "current"));
        assertThat(row.getStatus()).isEqualTo(PostingJdAnalysis.Status.FAILED);
        assertThat(row.getErrorStage()).isEqualTo("JD");
        assertThat(row.getErrorCode()).isEqualTo("INVALID");
        assertThat(row.getResult()).isNull();
    }

    @Test
    @DisplayName("'분석하기'로 제출본을 고정한 현재 요청의 성공을 저장할 때만 그 제출본으로 서류 분석 요청을 한 번 잇는다")
    void checksDocumentReadinessOnlyAfterCurrentSuccess() throws Exception {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        given(attempts.findByEventId("current")).willReturn(Optional.of(PostingAnalysisAttempt.first(row, submission(3))));

        handler.handle(success("p", 1, "current"));
        handler.handle(success("p", 2, "old"));
        then(documentRequests).shouldHaveNoInteractions();

        handler.handle(success("p", 2, "current"));
        handler.handle(success("p", 2, "current"));
        then(documentRequests).should(times(1)).requestIfReady(posting, 3);
        then(documentRequests).should(never()).requestIfReady(posting);

        var failedRow = new PostingJdAnalysis(posting, 2, "failed", OffsetDateTime.now());
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(failedRow));
        handler.handle(EventEnvelope.result(handler.support(), mapper.readTree("""
                {"applicant_id":1,"posting_public_id":"p","outcome":"FAILED","error":{"stage":"JD","code":"INVALID"}}
                """), "reply", "failed"));
        then(documentRequests).should(times(1)).requestIfReady(posting, 3);
    }

    @Test
    @DisplayName("제출본이 없는 JD 시도(버튼 도입 전 자동 요청)가 성공하면 서류 분석을 요청하지 않는다")
    void doesNotRequestDocumentWithoutPinnedSubmission() {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));

        handler.handle(success("p", 2, "current"));

        assertThat(row.getStatus()).isEqualTo(PostingJdAnalysis.Status.SUCCEEDED);
        then(documentRequests).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("서류 분석 요청 저장이 실패하면 같은 트랜잭션의 JD 성공 처리도 예외로 끝난다")
    void propagatesDocumentRequestFailure() {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        given(attempts.findByEventId("current")).willReturn(Optional.of(PostingAnalysisAttempt.first(row, submission(1))));
        willThrow(new IllegalArgumentException("snapshot")).given(documentRequests).requestIfReady(posting, 1);

        assertThatThrownBy(() -> handler.handle(success("p", 2, "current")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "SUCCEEDED"})
    void rejectsMissingErrorOrJdStatus(String outcome) {
        JsonNode data = mapper.createObjectNode().put("applicant_id", 1)
                .put("posting_public_id", "p").put("outcome", outcome);
        assertThatThrownBy(() -> handler.handle(EventEnvelope.result(handler.support(), data, "reply", "current")))
                .isInstanceOf(NonRetryableEventException.class);
        verifyNoInteractions(postings, analyses);
    }

    @ParameterizedTest
    @DisplayName("숫자 상태 또는 분석 내용이 전혀 없는 OK 응답은 저장하지 않는다")
    @ValueSource(strings = {
            "{\"outcome\":0,\"jd_status\":\"OK\",\"job\":\"개발\"}",
            "{\"outcome\":\"SUCCEEDED\",\"jd_status\":0,\"job\":\"개발\"}",
            "{\"outcome\":\"SUCCEEDED\",\"jd_status\":\"OK\"}",
            "{\"outcome\":\"SUCCEEDED\",\"jd_status\":\"OK\",\"tech_stack\":[],\"job\":\" \"}"
    })
    void rejectsInvalidSuccess(String json) throws Exception {
        ObjectNode data = mapper.readValue(json, ObjectNode.class);
        data.put("applicant_id", 1).put("posting_public_id", "p");
        assertThatThrownBy(() -> handler.handle(EventEnvelope.result(handler.support(), data, "reply", "current")))
                .isInstanceOf(NonRetryableEventException.class);
        verifyNoInteractions(postings, analyses);
    }

    @ParameterizedTest
    @DisplayName("잘못된 필드 타입은 변환하지 않고 원문이나 원인 예외도 노출하지 않는다")
    @ValueSource(strings = {
            "{\"job\":false}",
            "{\"role\":42}",
            "{\"responsibilities\":[true]}",
            "{\"requirements\":[{\"skills\":[1]}]}",
            "{\"experience_level\":{\"min_years\":\"공고원문\"}}",
            "{\"experience_level\":{\"min_years\":1.5}}"
    })
    void rejectsCoercionWithoutLeakingPayload(String json) throws Exception {
        ObjectNode data = mapper.readValue(json, ObjectNode.class);
        data.put("applicant_id", 1).put("posting_public_id", "p").put("outcome", "SUCCEEDED")
                .put("jd_status", "OK").putArray("tech_stack").addObject().put("skill", "Java");

        assertThatThrownBy(() -> handler.handle(EventEnvelope.result(handler.support(), data, "reply", "current")))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessageNotContaining("공고원문")
                .hasNoCause();
        verifyNoInteractions(postings, analyses);
    }

    @ParameterizedTest(name = "재시도 결과 제출 버전={0}")
    @ValueSource(ints = {0, 2})
    @DisplayName("JD 재시도 대상이 없거나 다시 연 시도의 제출본이 확정 제출본과 다르면 빈 값이고 커밋 후 발행을 등록하지 않는다")
    void retryWithoutMatchingAttemptRegistersNoPublication(int attemptSubmissionVersion) {
        // given
        PostingAnalysisPublishHelper publisher = mock(PostingAnalysisPublishHelper.class);
        PostingAnalysisAttemptService attemptService = mock(PostingAnalysisAttemptService.class);
        var retrying = new PostingJdAnalysisService(postings, analyses, publisher, owner, documentRequests, attempts,
                attemptService);
        var locked = ApplicantJobPosting.builder().jobPostingId(10L).publicId("p").jdVersion(2)
                .applicant(com.weiver.applicant.domain.Applicant.builder().applicantId(1L).build())
                .companyName("회사").positionName("백엔드").description("본문").build();
        PostingDocumentSubmission confirmed = mock(PostingDocumentSubmission.class);
        given(confirmed.getSubmissionVersion()).willReturn(3);
        Optional<PostingAnalysisAttempt> reopened = Optional.empty();
        if (attemptSubmissionVersion != 0) {
            PostingAnalysisAttempt other = mock(PostingAnalysisAttempt.class);
            given(other.getSubmissionVersion()).willReturn(attemptSubmissionVersion);
            reopened = Optional.of(other);
        }
        given(attemptService.retryFailed(org.mockito.ArgumentMatchers.eq("p"), org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq(PostingAnalysisAttempt.Stage.JD), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).willReturn(reopened);

        TransactionSynchronizationManager.initSynchronization();
        try {
            // when
            var result = retrying.retry(locked, confirmed);

            // then
            assertThat(result).isEmpty();
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        then(publisher).shouldHaveNoInteractions();
    }

    private PostingDocumentSubmission submission(int version) {
        return PostingDocumentSubmission.submit(posting, version, Map.of(), "hash", null, OffsetDateTime.now());
    }

    private EventEnvelope<JsonNode> success(String postingId, int version, String correlation) {
        JsonNode data = mapper.createObjectNode().put("applicant_id", 1).put("posting_public_id", postingId)
                .put("jd_version", version).put("outcome", "SUCCEEDED").put("jd_status", "OK").put("job", "개발");
        return EventEnvelope.result(EventType.POSTING_JD_ANALYSIS_COMPLETED, data, "reply", correlation);
    }
}
