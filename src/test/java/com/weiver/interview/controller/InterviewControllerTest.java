package com.weiver.interview.controller;

import com.weiver.applicant.domain.Applicant;
import com.weiver.global.common.UserRole;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.dto.response.InterviewAnalysisSubmitResponse;
import com.weiver.interview.dto.response.InterviewAnswerAudioResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionReportResponseDTO;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.service.InterviewHistoryService;
import com.weiver.interview.service.InterviewReportService;
import com.weiver.interview.service.InterviewAnswerVoiceService;
import com.weiver.interview.service.InterviewFlowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultHandlers.print;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InterviewController.class)
@AutoConfigureMockMvc(addFilters = false)
class InterviewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InterviewFlowService interviewFlowService;
    @MockitoBean
    private InterviewAnswerVoiceService interviewAnswerVoiceService;
    @MockitoBean
    private InterviewHistoryService interviewHistoryService;
    @MockitoBean
    private InterviewReportService interviewReportService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;
    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean
    private CookieProvider cookieProvider;

    private RequestPostProcessor customAuth(String publicId) {
        return request -> {
            AuthenticatedPrincipal principal = new AuthenticatedPrincipal(publicId, UserRole.APPLICANT);
            Authentication auth = new UsernamePasswordAuthenticationToken(
                    principal, null, List.of(new SimpleGrantedAuthority("ROLE_APPLICANT")));

            SecurityContextHolder.getContext().setAuthentication(auth);
            return request;
        };
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private RequestPostProcessor companyAuth(String publicId) {
        return request -> {
            AuthenticatedPrincipal principal = new AuthenticatedPrincipal(publicId, UserRole.COMPANY);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    principal, null, List.of(new SimpleGrantedAuthority("ROLE_COMPANY"))));
            return request;
        };
    }

    @Test
    @DisplayName("V4: 세션 상세 조회 성공 시 200과 세션 ID·공고 ID·상태 원문·시작 시각·리포트를 snake_case로 반환한다")
    void getInterviewSession_Success() throws Exception {
        // given
        String publicId = "applicant-public-id";
        UUID sessionId = UUID.randomUUID();
        given(interviewHistoryService.getDetail(publicId, sessionId)).willReturn(new InterviewSessionDetailResponseDTO(
                sessionId, "0f8fad5b-d9cb-469f-a165-70867728950e", "REPORT_COMPLETED",
                LocalDateTime.of(2026, 12, 6, 10, 0),
                new InterviewSessionReportResponseDTO(
                        Map.of("criteria_summary", Map.of("logic", Map.of("score", 4))),
                        Map.of("culture_axis_scores", Map.of()))));

        // when, then
        mockMvc.perform(get("/api/interviews/{interviewSessionId}", sessionId).with(customAuth(publicId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.data.interview_session_id").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.posting_public_id").value("0f8fad5b-d9cb-469f-a165-70867728950e"))
                .andExpect(jsonPath("$.data.status").value("REPORT_COMPLETED"))
                .andExpect(jsonPath("$.data.started_at").value("2026-12-06T10:00:00"))
                .andExpect(jsonPath("$.data.report.skill_analysis.criteria_summary.logic.score").value(4))
                .andExpect(jsonPath("$.data.report.culture_analysis").exists())
                .andExpect(jsonPath("$.data.transcript").doesNotExist());
    }

    @Test
    @DisplayName("V4: 리포트가 없고 공고 없는 기존 세션이면 report와 posting_public_id가 null이다")
    void getInterviewSession_NullReportAndPosting() throws Exception {
        // given
        String publicId = "applicant-public-id";
        UUID sessionId = UUID.randomUUID();
        given(interviewHistoryService.getDetail(publicId, sessionId)).willReturn(new InterviewSessionDetailResponseDTO(
                sessionId, null, "FINISHED", LocalDateTime.of(2026, 12, 6, 10, 0), null));

        // when, then
        mockMvc.perform(get("/api/interviews/{interviewSessionId}", sessionId).with(customAuth(publicId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.posting_public_id").isEmpty())
                .andExpect(jsonPath("$.data.report").isEmpty());
    }

    @Test
    @DisplayName("V4: 세션 상세는 비인증 401 UNAUTHORIZED, 기업 계정 403 FORBIDDEN이고 서비스를 부르지 않는다")
    void getInterviewSession_RejectsUnauthenticatedAndCompany() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(get("/api/interviews/{interviewSessionId}", sessionId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/interviews/{interviewSessionId}", sessionId).with(companyAuth("company-public-id")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(interviewHistoryService);
    }

    @Test
    @DisplayName("V4: 없거나 타인의 세션이면 404 INTERVIEW_SESSION_NOT_FOUND다")
    void getInterviewSession_NotFound() throws Exception {
        // given
        String publicId = "applicant-public-id";
        UUID sessionId = UUID.randomUUID();
        given(interviewHistoryService.getDetail(publicId, sessionId))
                .willThrow(new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));

        // when, then
        mockMvc.perform(get("/api/interviews/{interviewSessionId}", sessionId).with(customAuth(publicId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("INTERVIEW_SESSION_NOT_FOUND"));
    }

    @Test
    @DisplayName("면접 분석 요청 성공 시 200과 세션 ID·상태만 반환하고 다음 응시 가능 시점은 없다")
    void requestInterviewAnalysis_Success() throws Exception {
        // given
        String publicId = "applicant-public-id";
        UUID sessionId = UUID.randomUUID();
        given(interviewFlowService.requestAnalysis(eq(sessionId), eq(publicId)))
                .willReturn(new InterviewAnalysisSubmitResponse(sessionId, "TRANSCRIPT_SAVE_REQUESTED"));

        // when, then
        mockMvc.perform(post("/api/interviews/{interviewSessionId}/analysis", sessionId)
                        .with(customAuth(publicId))
                        .contentType(MediaType.APPLICATION_JSON))
                .andDo(print())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.data.interview_session_id").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.status").value("TRANSCRIPT_SAVE_REQUESTED"))
                .andExpect(jsonPath("$.data.next_available_interview_at").doesNotExist());

        verify(interviewFlowService).requestAnalysis(eq(sessionId), eq(publicId));
    }

    @Test
    @DisplayName("엣지 케이스: Principal이 없으면 면접 분석 요청 시 UNAUTHORIZED 에러가 발생한다")
    void requestInterviewAnalysis_WithoutPrincipal_ThrowsUnauthorized() throws Exception {
        // when, then
        mockMvc.perform(post("/api/interviews/{interviewSessionId}/analysis", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON))
                .andDo(print())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    // ===================== 답변 녹음 제출 =====================

    private static final String AUDIO_URL = "/api/interviews/{id}/answers/audio";

    private MockMultipartFile audioFile() {
        return new MockMultipartFile("file", "answer.webm", "audio/webm;codecs=opus", "fake-audio".getBytes());
    }

    @Test
    @DisplayName("답변 녹음 제출 성공 시 200과 세션 정보만 반환하고 인식 결과는 내려주지 않는다")
    void submitAudioAnswer_Success() throws Exception {
        // given
        UUID sessionId = UUID.randomUUID();
        given(interviewAnswerVoiceService.submitAudioAnswer(
                eq(sessionId), eq("applicant-public-id"), eq("S_01_00"), eq(1), any()))
                .willReturn(new InterviewAnswerAudioResponseDTO(sessionId, "WAITING_FOR_QUESTION", "S_01_00", 1));

        // when & then
        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .file(audioFile())
                        .param("question_code", "S_01_00")
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andDo(print())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.interview_session_id").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.status").value("WAITING_FOR_QUESTION"))
                .andExpect(jsonPath("$.data.question_code").value("S_01_00"))
                .andExpect(jsonPath("$.data.sequence").value(1))
                .andExpect(jsonPath("$.data.answer").doesNotExist())
                .andExpect(jsonPath("$.data.transcript").doesNotExist());
    }

    @Test
    @DisplayName("답변 녹음 제출 실패 경로는 HTTP 상태와 errorCode를 함께 반환한다")
    void submitAudioAnswer_FailurePaths() throws Exception {
        UUID sessionId = UUID.randomUUID();
        assertAudioFailure(sessionId, ErrorCode.INTERVIEW_ANSWER_AUDIO_INVALID, 400);
        assertAudioFailure(sessionId, ErrorCode.INTERVIEW_ANSWER_TOO_LONG, 400);
        assertAudioFailure(sessionId, ErrorCode.INTERVIEW_ANSWER_NOT_RECOGNIZED, 422);
        assertAudioFailure(sessionId, ErrorCode.INTERVIEW_QUESTION_NOT_READY, 409);
        assertAudioFailure(sessionId, ErrorCode.INTERVIEW_ALREADY_COMPLETED, 409);
        assertAudioFailure(sessionId, ErrorCode.SPEECH_PROVIDER_RATE_LIMITED, 429);
        assertAudioFailure(sessionId, ErrorCode.SPEECH_TRANSCRIPTION_FAILED, 502);
    }

    private void assertAudioFailure(UUID sessionId, ErrorCode errorCode, int httpStatus) throws Exception {
        // 같은 mock에 예외를 반복 설정하므로 호출부가 예외를 던지지 않는 willThrow().given() 형태를 쓴다.
        willThrow(new BusinessException(errorCode))
                .given(interviewAnswerVoiceService).submitAudioAnswer(any(), any(), any(), any(), any());

        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .file(audioFile())
                        .param("question_code", "S_01_00")
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.errorCode").value(errorCode.name()));
    }

    @Test
    @DisplayName("답변 녹음 제출이 다른 갱신과 낙관적 락으로 충돌하면 409와 INTERVIEW_SESSION_CONFLICT를 반환한다")
    void submitAudioAnswer_OptimisticLockConflict_Returns409() throws Exception {
        // given: 실제로는 트랜잭션 커밋 시점에 서비스 프록시 밖으로 던져진다.
        UUID sessionId = UUID.randomUUID();
        willThrow(new ObjectOptimisticLockingFailureException(InterviewSession.class, 1L))
                .given(interviewAnswerVoiceService).submitAudioAnswer(any(), any(), any(), any(), any());

        // when & then
        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .file(audioFile())
                        .param("question_code", "S_01_00")
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value(ErrorCode.INTERVIEW_SESSION_CONFLICT.name()))
                .andExpect(jsonPath("$.message").value(ErrorCode.INTERVIEW_SESSION_CONFLICT.defaultMessage));
    }

    @Test
    @DisplayName("면접 세션이 아닌 엔티티의 낙관적 락 예외는 면접 충돌 코드가 아니라 기존처럼 500 INTERNAL_SERVER_ERROR다")
    void submitAudioAnswer_NonInterviewEntityConflict_Returns500() throws Exception {
        // given: Hibernate는 @Version이 없어도 UPDATE/DELETE가 0행이면 같은 예외를 던진다.
        UUID sessionId = UUID.randomUUID();
        willThrow(new ObjectOptimisticLockingFailureException(Applicant.class, 1L))
                .given(interviewAnswerVoiceService).submitAudioAnswer(any(), any(), any(), any(), any());

        // when & then
        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .file(audioFile())
                        .param("question_code", "S_01_00")
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value(ErrorCode.INTERNAL_SERVER_ERROR.name()));
    }

    @Test
    @DisplayName("답변 녹음 제출 시 file 파트나 question_code·sequence가 없으면 400을 반환하고 서비스를 호출하지 않는다")
    void submitAudioAnswer_MissingParts() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .param("question_code", "S_01_00")
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andExpect(status().isBadRequest());

        mockMvc.perform(multipart(AUDIO_URL, sessionId)
                        .file(audioFile())
                        .param("sequence", "1")
                        .with(customAuth("applicant-public-id")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value(ErrorCode.BIND_FAILED.name()));

        verifyNoInteractions(interviewAnswerVoiceService);
    }
}
