package com.weiver.jobposting.event.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Failure;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisCompletedData.Outcome;
import com.weiver.jobposting.service.PostingDocumentAnalysisResultService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class PostingDocumentAnalysisCompletedHandlerTest {

    private static final String CORRELATION = "request-event-id";
    private static final String SECRET_VALUE = "secret-원문-값";

    private final ObjectMapper mapper = new ObjectMapper();
    private final PostingDocumentAnalysisResultService service = mock(PostingDocumentAnalysisResultService.class);
    private final PostingDocumentAnalysisCompletedHandler handler =
            new PostingDocumentAnalysisCompletedHandler(mapper, service);

    @Test
    @DisplayName("POSTING_DOCUMENT_ANALYSIS_COMPLETED를 처리한다")
    void supportsCompletedEvent() {
        assertThat(handler.support()).isEqualTo(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED);
    }

    @Test
    @DisplayName("성공 회신을 그대로 읽어 correlation_id와 함께 서비스로 넘긴다")
    void passesSuccess() {
        // when
        handler.handle(envelope(CORRELATION, success()));

        // then
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.SUCCEEDED, null, JdStatus.OK, "개발", "백엔드", "pdf", null));
    }

    @Test
    @DisplayName("실패 회신의 error.stage·code와 portfolio 값을 그대로 넘긴다")
    void passesFailure() {
        // given
        ObjectNode data = failure();

        // when
        handler.handle(envelope(CORRELATION, data));

        // then
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.FAILED, new Failure("PORTFOLIO_DOWNLOAD", "S3_ACCESS_DENIED"),
                null, null, null, "unavailable", "S3_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("job·role이 없는 성공은 형식 오류가 아니므로 null 그대로 서비스로 넘긴다")
    void passesSuccessWithoutJobAndRole() {
        // given
        ObjectNode data = success();
        data.remove("job");
        data.putNull("role");

        // when
        handler.handle(envelope(CORRELATION, data));

        // then
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.SUCCEEDED, null, JdStatus.OK, null, null, "pdf", null));
    }

    @Test
    @DisplayName("빈 job·role 문자열은 null로 바꾸지 않고 원문 그대로 넘긴다")
    void keepsBlankJobAndRole() {
        // given
        ObjectNode data = success();
        data.put("job", "");
        data.put("role", " ");

        // when
        handler.handle(envelope(CORRELATION, data));

        // then
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.SUCCEEDED, null, JdStatus.OK, "", " ", "pdf", null));
    }

    @Test
    @DisplayName("jd_status가 null이거나 INSUFFICIENT여도, 길이가 정확히 한도이면 통과한다")
    void acceptsBoundaryValues() {
        // given
        ObjectNode data = success();
        data.putNull("jd_status");
        data.put("job", "가".repeat(50));
        data.put("role", "r".repeat(50));
        data.put("portfolio_status", "none");
        data.put("portfolio_issue", "i".repeat(50));
        ObjectNode insufficient = success();
        insufficient.put("jd_status", "INSUFFICIENT");

        // when
        handler.handle(envelope(CORRELATION, data));
        handler.handle(envelope(CORRELATION, insufficient));

        // then
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.SUCCEEDED, null, null, "가".repeat(50), "r".repeat(50),
                "none", "i".repeat(50)));
        then(service).should().complete(CORRELATION, new PostingDocumentAnalysisCompletedData(
                1L, "posting-a", 2, 3, Outcome.SUCCEEDED, null, JdStatus.INSUFFICIENT, "개발", "백엔드", "pdf", null));
    }

    @Test
    @DisplayName("correlation_id가 없거나 비었으면 DLQ로 보낸다")
    void rejectsMissingCorrelation() {
        assertThatThrownBy(() -> handler.handle(envelope(null, success())))
                .isInstanceOf(NonRetryableEventException.class);
        assertThatThrownBy(() -> handler.handle(envelope(" ", success())))
                .isInstanceOf(NonRetryableEventException.class);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("data가 없으면 DLQ로 보낸다")
    void rejectsMissingData() {
        assertThatThrownBy(() -> handler.handle(envelope(CORRELATION, null)))
                .isInstanceOf(NonRetryableEventException.class);
        verifyNoInteractions(service);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformed")
    @DisplayName("형식이 어긋난 회신은 서비스를 부르지 않고 원문 없이 NonRetryable로 DLQ에 보낸다")
    void rejectsMalformed(Consumer<ObjectNode> change) {
        // given
        ObjectNode data = success();
        change.accept(data);

        // when / then
        assertThatThrownBy(() -> handler.handle(envelope(CORRELATION, data)))
                .isInstanceOf(NonRetryableEventException.class)
                .hasNoCause()
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(SECRET_VALUE));
        verifyNoInteractions(service);
    }

    static Stream<Arguments> malformed() {
        return Stream.of(
                // 식별 정보
                bad("applicant_id 문자열", d -> d.put("applicant_id", "1")),
                bad("applicant_id 누락", d -> d.remove("applicant_id")),
                bad("applicant_id 소수", d -> d.put("applicant_id", 1.5)),
                bad("applicant_id null", d -> d.putNull("applicant_id")),
                bad("posting_public_id 공백", d -> d.put("posting_public_id", " ")),
                bad("posting_public_id 누락", d -> d.remove("posting_public_id")),
                bad("posting_public_id 숫자", d -> d.put("posting_public_id", 123)),
                bad("jd_version 문자열", d -> d.put("jd_version", "2")),
                bad("jd_version 소수", d -> d.put("jd_version", 2.5)),
                bad("jd_version 2.0", d -> d.put("jd_version", 2.0)),
                bad("jd_version null", d -> d.putNull("jd_version")),
                bad("jd_version 누락", d -> d.remove("jd_version")),
                bad("jd_version int 범위 초과", d -> d.put("jd_version", 3_000_000_000L)),
                bad("submission_version 문자열", d -> d.put("submission_version", "3")),
                bad("submission_version 소수", d -> d.put("submission_version", 3.5)),
                bad("submission_version 누락", d -> d.remove("submission_version")),
                // 상태값
                bad("outcome 숫자(순번)", d -> d.put("outcome", 0)),
                bad("outcome 소문자", d -> d.put("outcome", "succeeded")),
                bad("outcome 다른 값", d -> d.put("outcome", SECRET_VALUE)),
                bad("outcome 누락", d -> d.remove("outcome")),
                bad("jd_status 소문자", d -> d.put("jd_status", "ok")),
                bad("jd_status 숫자", d -> d.put("jd_status", 0)),
                bad("jd_status 다른 값", d -> d.put("jd_status", "PARTIAL")),
                bad("portfolio_status 대문자", d -> d.put("portfolio_status", "PDF")),
                bad("portfolio_status 미지정 값", d -> d.put("portfolio_status", SECRET_VALUE)),
                bad("portfolio_status 숫자", d -> d.put("portfolio_status", 1)),
                // 문자열 필드 타입
                bad("job 숫자", d -> d.put("job", 123)),
                bad("role 불리언", d -> d.put("role", true)),
                bad("portfolio_issue 숫자", d -> d.put("portfolio_issue", 5)),
                bad("job 객체", d -> d.putObject("job").put("x", SECRET_VALUE)),
                // 길이
                bad("job 51자", d -> d.put("job", "가".repeat(51))),
                bad("role 51자", d -> d.put("role", "r".repeat(51))),
                bad("portfolio_issue 51자", d -> d.put("portfolio_issue", "i".repeat(51))),
                // 성공·실패 정합성
                bad("성공인데 error 있음", d -> d.putObject("error").put("stage", "S").put("code", "C")),
                bad("실패인데 error 누락", d -> d.put("outcome", "FAILED")),
                bad("실패인데 error null", d -> d.put("outcome", "FAILED").putNull("error")),
                bad("실패인데 error.stage 공백", d -> failed(d).put("stage", " ")),
                bad("실패인데 error.code 누락", d -> failed(d).remove("code")),
                bad("실패인데 error.stage 숫자", d -> failed(d).put("stage", 1)),
                bad("실패인데 error 문자열", d -> d.put("outcome", "FAILED").put("error", SECRET_VALUE)),
                bad("error.stage 51자", d -> failed(d).put("stage", "s".repeat(51))),
                bad("error.code 51자", d -> failed(d).put("code", "c".repeat(51)))
        );
    }

    private static ObjectNode failed(ObjectNode data) {
        data.put("outcome", "FAILED");
        return data.putObject("error").put("stage", "PORTFOLIO_DOWNLOAD").put("code", "S3_ACCESS_DENIED");
    }

    private static Arguments bad(String name, Consumer<ObjectNode> change) {
        return Arguments.of(Named.of(name, change));
    }

    private ObjectNode success() {
        ObjectNode data = mapper.createObjectNode();
        data.put("applicant_id", 1);
        data.put("posting_public_id", "posting-a");
        data.put("jd_version", 2);
        data.put("submission_version", 3);
        data.put("outcome", "SUCCEEDED");
        data.putNull("error");
        data.put("jd_status", "OK");
        data.put("job", "개발");
        data.put("role", "백엔드");
        data.put("portfolio_status", "pdf");
        data.putNull("portfolio_issue");
        return data;
    }

    private ObjectNode failure() {
        ObjectNode data = success();
        data.put("outcome", "FAILED");
        data.putObject("error").put("stage", "PORTFOLIO_DOWNLOAD").put("code", "S3_ACCESS_DENIED");
        data.putNull("jd_status");
        data.putNull("job");
        data.putNull("role");
        data.put("portfolio_status", "unavailable");
        data.put("portfolio_issue", "S3_ACCESS_DENIED");
        return data;
    }

    private EventEnvelope<JsonNode> envelope(String correlationId, JsonNode data) {
        return EventEnvelope.result(EventType.POSTING_DOCUMENT_ANALYSIS_COMPLETED, data, "result-event-id",
                correlationId);
    }
}
