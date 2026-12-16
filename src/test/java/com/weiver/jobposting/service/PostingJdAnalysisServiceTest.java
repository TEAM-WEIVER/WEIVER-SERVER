package com.weiver.jobposting.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.event.handler.PostingJdAnalysisCompletedHandler;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.repository.PostingAnalysisAttemptRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class PostingJdAnalysisServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ApplicantJobPostingRepository postings = mock(ApplicantJobPostingRepository.class);
    private final PostingJdAnalysisRepository analyses = mock(PostingJdAnalysisRepository.class);
    private final ApplicantJobPostingService owner = mock(ApplicantJobPostingService.class);
    private final PostingDocumentAnalysisRequestService documentRequests = mock(PostingDocumentAnalysisRequestService.class);
    private final PostingJdAnalysisService service = new PostingJdAnalysisService(
            postings, analyses, mock(DomainEventPublisher.class), owner, documentRequests, mock(PostingAnalysisAttemptRepository.class));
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
        assertThat(row.getJdStatus()).isEqualTo(PostingJdAnalysis.JdStatus.INSUFFICIENT);
        var finished = row.getFinishedAt();
        handler.handle(success("p", 2, "current"));
        assertThat(row.getFinishedAt()).isEqualTo(finished);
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
    @DisplayName("현재 요청의 성공을 저장할 때만 같은 공고 잠금 안에서 서류 분석 준비 검사를 한 번 부른다")
    void checksDocumentReadinessOnlyAfterCurrentSuccess() throws Exception {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));

        handler.handle(success("p", 1, "current"));
        handler.handle(success("p", 2, "old"));
        then(documentRequests).shouldHaveNoInteractions();

        handler.handle(success("p", 2, "current"));
        handler.handle(success("p", 2, "current"));
        then(documentRequests).should(times(1)).requestIfReady(posting);

        var failedRow = new PostingJdAnalysis(posting, 2, "failed", OffsetDateTime.now());
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(failedRow));
        handler.handle(EventEnvelope.result(handler.support(), mapper.readTree("""
                {"applicant_id":1,"posting_public_id":"p","outcome":"FAILED","error":{"stage":"JD","code":"INVALID"}}
                """), "reply", "failed"));
        then(documentRequests).should(times(1)).requestIfReady(posting);
    }

    @Test
    @DisplayName("서류 분석 요청 저장이 실패하면 같은 트랜잭션의 JD 성공 처리도 예외로 끝난다")
    void propagatesDocumentRequestFailure() {
        var row = new PostingJdAnalysis(posting, 2, "current", OffsetDateTime.now());
        given(postings.findForAnalysisUpdate("p", 1L)).willReturn(Optional.of(posting));
        given(analyses.findByPosting_JobPostingIdAndJdVersion(10L, 2)).willReturn(Optional.of(row));
        willThrow(new IllegalArgumentException("snapshot")).given(documentRequests).requestIfReady(posting);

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

    private EventEnvelope<JsonNode> success(String postingId, int version, String correlation) {
        JsonNode data = mapper.createObjectNode().put("applicant_id", 1).put("posting_public_id", postingId)
                .put("jd_version", version).put("outcome", "SUCCEEDED").put("jd_status", "INSUFFICIENT");
        return EventEnvelope.result(EventType.POSTING_JD_ANALYSIS_COMPLETED, data, "reply", correlation);
    }
}
