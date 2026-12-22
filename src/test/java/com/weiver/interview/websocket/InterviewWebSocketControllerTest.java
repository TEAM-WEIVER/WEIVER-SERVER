package com.weiver.interview.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.applicant.domain.Applicant;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.dto.request.InterviewAnswerSubmitRequest;
import com.weiver.interview.dto.request.InterviewStartRequest;
import com.weiver.interview.dto.response.InterviewStartResponse;
import com.weiver.interview.dto.response.InterviewWebSocketMessageResponse;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.service.InterviewFlowService;
import com.weiver.interview.type.InterviewSessionStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.support.AnnotationExceptionHandlerMethodResolver;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.lang.reflect.Method;
import java.security.Principal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class InterviewWebSocketControllerTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";

    private final InterviewFlowService interviewFlowService = mock(InterviewFlowService.class);
    private final InterviewWebSocketController controller = new InterviewWebSocketController(interviewFlowService);

    @Test
    @DisplayName("WebSocket 면접 시작 메시지는 지원자 publicId로 세션을 시작하고 SESSION_STARTED 응답을 반환한다")
    void startInterview_ReturnsSessionStartedMessage() {
        UUID sessionId = UUID.randomUUID();
        InterviewStartRequest request = new InterviewStartRequest("TECHNICAL", "0f8fad5b-d9cb-469f-a165-70867728950e");

        given(interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, request))
                .willReturn(new InterviewStartResponse(sessionId, InterviewSessionStatus.WAITING_FOR_QUESTION.name()));

        InterviewWebSocketMessageResponse response = controller.startInterview(request, principal());

        assertThat(response.type()).isEqualTo("SESSION_STARTED");
        assertThat(response.interviewSessionId()).isEqualTo(sessionId);
        assertThat(response.status()).isEqualTo("WAITING_FOR_QUESTION");
        verify(interviewFlowService).startInterview(APPLICANT_PUBLIC_ID, request);
    }

    @Test
    @DisplayName("WebSocket 답변 제출 메시지는 지원자 publicId와 세션 UUID를 서비스에 전달한다")
    void submitAnswer_ReturnsServiceResponse() {
        UUID sessionId = UUID.randomUUID();
        InterviewAnswerSubmitRequest request = new InterviewAnswerSubmitRequest("S_01_00", 1, "답변");
        InterviewWebSocketMessageResponse serviceResponse =
                InterviewWebSocketMessageResponse.answerAccepted(sessionId);

        given(interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID, request))
                .willReturn(serviceResponse);

        InterviewWebSocketMessageResponse response = controller.submitAnswer(sessionId, request, principal());

        assertThat(response).isSameAs(serviceResponse);
        verify(interviewFlowService).submitAnswer(sessionId, APPLICANT_PUBLIC_ID, request);
    }

    @Test
    @DisplayName("면접 시작 중 분석 미완료 업무 예외가 나면 ERROR 메시지로 오류 코드와 기본 메시지를 반환한다")
    void handleBusinessException_AnalysisNotCompleted_ReturnsErrorMessage() {
        // given
        InterviewStartRequest request = new InterviewStartRequest("TECHNICAL", "0f8fad5b-d9cb-469f-a165-70867728950e");
        given(interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, request))
                .willThrow(new BusinessException(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED));

        // when: 실제 STOMP 처리에서는 메시지 핸들러가 던진 예외를 @MessageExceptionHandler가 받는다.
        BusinessException thrown = catchBusinessException(() -> controller.startInterview(request, principal()));
        InterviewWebSocketMessageResponse response = controller.handleBusinessException(thrown);

        // then
        assertThat(response.type()).isEqualTo("ERROR");
        assertThat(response.errorCode()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
        assertThat(response.message()).isEqualTo("지원자 분석이 완료되지 않았습니다.");
        assertThat(response.interviewSessionId()).isNull();
        assertThat(response.status()).isNull();
        assertThat(response.questionCode()).isNull();
        assertThat(response.sequence()).isNull();
        assertThat(response.question()).isNull();
    }

    @Test
    @DisplayName("면접 시작이 공고 분석 사유로 거절되면 ERROR 메시지의 message에 사유 안내가 그대로 나간다")
    void startInterview_AnalysisRejection_SendsReasonMessage() {
        // given
        InterviewStartRequest request = new InterviewStartRequest("TECHNICAL", "0f8fad5b-d9cb-469f-a165-70867728950e");
        String reason = "공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요.";
        given(interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, request))
                .willThrow(new BusinessException(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED, reason));

        // when
        BusinessException thrown = catchBusinessException(() -> controller.startInterview(request, principal()));
        JsonNode frame = new ObjectMapper().valueToTree(controller.handleBusinessException(thrown));

        // then
        assertThat(frame.path("type").asText()).isEqualTo("ERROR");
        assertThat(frame.path("error_code").asText()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
        assertThat(frame.path("message").asText()).isEqualTo(reason);
        assertThat(frame.get("interview_session_id").isNull()).isTrue();
    }

    @Test
    @DisplayName("업무 예외에 지정된 메시지가 있으면 ERROR 메시지에 그 메시지를 그대로 담는다")
    void handleBusinessException_CustomMessage_KeepsMessage() {
        // given
        BusinessException exception = new BusinessException(ErrorCode.BAD_REQUEST, "질문 번호가 맞지 않습니다.");

        // when
        InterviewWebSocketMessageResponse response = controller.handleBusinessException(exception);

        // then
        assertThat(response.errorCode()).isEqualTo("BAD_REQUEST");
        assertThat(response.message()).isEqualTo("질문 번호가 맞지 않습니다.");
    }

    @Test
    @DisplayName("ERROR 메시지는 error_code(snake_case)로 직렬화되고 정상 메시지의 error_code는 null이다")
    void errorMessage_SerializesErrorCodeInSnakeCase() throws Exception {
        // given
        ObjectMapper objectMapper = new ObjectMapper();

        // when
        JsonNode error = objectMapper.valueToTree(
                InterviewWebSocketMessageResponse.error(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED, "지원자 분석이 완료되지 않았습니다."));
        JsonNode accepted = objectMapper.valueToTree(InterviewWebSocketMessageResponse.answerAccepted(UUID.randomUUID()));

        // then
        assertThat(error.get("type").asText()).isEqualTo("ERROR");
        assertThat(error.get("error_code").asText()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
        assertThat(error.has("errorCode")).isFalse();
        assertThat(accepted.get("error_code").isNull()).isTrue();
    }

    @Test
    @DisplayName("업무 예외 핸들러는 요청한 연결에만 /queue/interviews로 보낸다(broadcast=false)")
    void handleBusinessException_SendsOnlyToRequestingSession() throws Exception {
        // given
        Method handler = InterviewWebSocketController.class.getMethod("handleBusinessException", BusinessException.class);

        // when
        MessageExceptionHandler exceptionHandler = handler.getAnnotation(MessageExceptionHandler.class);
        SendToUser sendToUser = handler.getAnnotation(SendToUser.class);

        // then
        assertThat(exceptionHandler.value()).containsExactly(BusinessException.class);
        assertThat(sendToUser.destinations()).containsExactly("/queue/interviews");
        assertThat(sendToUser.broadcast()).isFalse();
    }

    @Test
    @DisplayName("답변 제출 중 업무 예외가 나면 ERROR 메시지로 오류 코드를 반환한다")
    void handleBusinessException_SubmitAnswerFailure_ReturnsErrorMessage() {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewAnswerSubmitRequest request = new InterviewAnswerSubmitRequest("S_01_00", 1, "답변");
        given(interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID, request))
                .willThrow(new BusinessException(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED));

        // when
        BusinessException thrown = catchBusinessException(() -> controller.submitAnswer(sessionId, request, principal()));
        InterviewWebSocketMessageResponse response = controller.handleBusinessException(thrown);

        // then
        assertThat(response.type()).isEqualTo("ERROR");
        assertThat(response.errorCode()).isEqualTo("APPLICANT_ANALYSIS_NOT_COMPLETED");
    }

    @Test
    @DisplayName("답변 제출 중 낙관적 락 충돌이 나면 ERROR 메시지로 INTERVIEW_SESSION_CONFLICT와 기본 메시지를 반환한다")
    void handleOptimisticLockingFailure_SubmitAnswerConflict_ReturnsConflictError() {
        // given: 실제로는 트랜잭션 커밋 시점에 서비스 프록시 밖으로 던져진다.
        UUID sessionId = UUID.randomUUID();
        InterviewAnswerSubmitRequest request = new InterviewAnswerSubmitRequest("S_01_00", 1, "답변");
        given(interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID, request))
                .willThrow(new ObjectOptimisticLockingFailureException(InterviewSession.class, 1L));

        // when
        ObjectOptimisticLockingFailureException thrown = catchThrowableOfType(
                ObjectOptimisticLockingFailureException.class,
                () -> controller.submitAnswer(sessionId, request, principal()));
        InterviewWebSocketMessageResponse response = controller.handleOptimisticLockingFailure(thrown);

        // then
        assertThat(response.type()).isEqualTo("ERROR");
        assertThat(response.errorCode()).isEqualTo("INTERVIEW_SESSION_CONFLICT");
        assertThat(response.message()).isEqualTo(ErrorCode.INTERVIEW_SESSION_CONFLICT.defaultMessage);
        assertThat(response.interviewSessionId()).isNull();
        assertThat(response.questionCode()).isNull();
        assertThat(response.sequence()).isNull();
    }

    @Test
    @DisplayName("낙관적 락 충돌 핸들러는 요청한 연결에만 /queue/interviews로 보낸다(broadcast=false)")
    void handleOptimisticLockingFailure_SendsOnlyToRequestingSession() throws Exception {
        // given
        Method handler = InterviewWebSocketController.class.getMethod(
                "handleOptimisticLockingFailure", ObjectOptimisticLockingFailureException.class);

        // when
        MessageExceptionHandler exceptionHandler = handler.getAnnotation(MessageExceptionHandler.class);
        SendToUser sendToUser = handler.getAnnotation(SendToUser.class);

        // then
        assertThat(exceptionHandler.value()).containsExactly(ObjectOptimisticLockingFailureException.class);
        assertThat(sendToUser.destinations()).containsExactly("/queue/interviews");
        assertThat(sendToUser.broadcast()).isFalse();
    }

    @Test
    @DisplayName("STOMP 예외 해석기는 낙관적 락 예외를 충돌 핸들러로, 업무 예외를 업무 예외 핸들러로 보낸다")
    void exceptionHandlerResolver_RoutesEachExceptionToItsHandler() {
        // given: Spring이 @MessageExceptionHandler를 고를 때 쓰는 해석기
        AnnotationExceptionHandlerMethodResolver resolver =
                new AnnotationExceptionHandlerMethodResolver(InterviewWebSocketController.class);

        // when
        Method conflictHandler = resolver.resolveMethod(
                new ObjectOptimisticLockingFailureException(InterviewSession.class, 1L));
        Method businessHandler = resolver.resolveMethod(new BusinessException(ErrorCode.BAD_REQUEST));

        // then
        assertThat(conflictHandler.getName()).isEqualTo("handleOptimisticLockingFailure");
        assertThat(businessHandler.getName()).isEqualTo("handleBusinessException");
    }

    @Test
    @DisplayName("면접 세션이 아닌 엔티티의 낙관적 락 예외는 ERROR 메시지로 바꾸지 않고 다시 던진다")
    void handleOptimisticLockingFailure_NonInterviewEntity_Rethrows() {
        // given: Hibernate는 @Version이 없어도 UPDATE/DELETE가 0행이면 같은 예외를 던진다.
        ObjectOptimisticLockingFailureException exception =
                new ObjectOptimisticLockingFailureException(Applicant.class, 1L);

        // when & then
        assertThatThrownBy(() -> controller.handleOptimisticLockingFailure(exception)).isSameAs(exception);
    }

    @Test
    @DisplayName("principal이 없으면 UNAUTHORIZED 업무 예외가 ERROR 메시지로 바뀐다")
    void handleBusinessException_NoPrincipal_ReturnsUnauthorizedError() {
        // given
        InterviewStartRequest request = new InterviewStartRequest("TECHNICAL", "0f8fad5b-d9cb-469f-a165-70867728950e");

        // when
        BusinessException thrown = catchBusinessException(() -> controller.startInterview(request, null));
        InterviewWebSocketMessageResponse response = controller.handleBusinessException(thrown);

        // then
        assertThat(response.type()).isEqualTo("ERROR");
        assertThat(response.errorCode()).isEqualTo("UNAUTHORIZED");
        verifyNoInteractions(interviewFlowService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VALIDATION_FAILED", "JOB_POSTING_NOT_FOUND", "RESUME_NOT_FOUND"})
    @DisplayName("V3: 면접 시작의 공고 검증 실패(VALIDATION_FAILED·JOB_POSTING_NOT_FOUND·RESUME_NOT_FOUND)는 ERROR 메시지로 바뀐다")
    void handleBusinessException_PostingStartFailure_ReturnsErrorMessage(String errorCode) {
        // given
        InterviewStartRequest request = new InterviewStartRequest("TECHNICAL", "0f8fad5b-d9cb-469f-a165-70867728950e");
        ErrorCode code = ErrorCode.valueOf(errorCode);
        given(interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, request)).willThrow(new BusinessException(code));

        // when
        BusinessException thrown = catchBusinessException(() -> controller.startInterview(request, principal()));
        InterviewWebSocketMessageResponse response = controller.handleBusinessException(thrown);

        // then
        assertThat(response.type()).isEqualTo("ERROR");
        assertThat(response.errorCode()).isEqualTo(errorCode);
        assertThat(response.message()).isEqualTo(code.defaultMessage);
        assertThat(response.interviewSessionId()).isNull();
    }

    @Test
    @DisplayName("V3: STOMP 시작 payload의 posting_public_id(snake_case)와 interview_type을 요청 DTO로 읽는다")
    void startRequest_DeserializesPostingPublicId() throws Exception {
        // when
        InterviewStartRequest request = new ObjectMapper().readValue(
                "{\"interview_type\":\"TECHNICAL\",\"posting_public_id\":\"0f8fad5b-d9cb-469f-a165-70867728950e\"}",
                InterviewStartRequest.class);

        // then
        assertThat(request.interviewType()).isEqualTo("TECHNICAL");
        assertThat(request.postingPublicId()).isEqualTo("0f8fad5b-d9cb-469f-a165-70867728950e");
    }

    private BusinessException catchBusinessException(Runnable action) {
        try {
            action.run();
        } catch (BusinessException e) {
            return e;
        }
        throw new AssertionError("BusinessException이 발생해야 한다");
    }

    private Principal principal() {
        return () -> APPLICANT_PUBLIC_ID;
    }
}
