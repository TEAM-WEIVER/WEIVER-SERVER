package com.weiver.interview.controller;

import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.interview.dto.response.InterviewReportDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewReportSummaryResponseDTO;
import com.weiver.interview.dto.response.InterviewTranscriptResponseDTO;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.interview.service.InterviewAnswerVoiceService;
import com.weiver.interview.service.InterviewFlowService;
import com.weiver.interview.service.InterviewHistoryService;
import com.weiver.interview.service.InterviewReportService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({InterviewReportController.class, InterviewController.class})
@AutoConfigureMockMvc(addFilters = false)
class InterviewReportControllerTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final String LIST_PATH = "/api/interview-reports";
    private static final String REPORT_PATH = "/api/interviews/{interviewSessionId}/report";
    private static final String TRANSCRIPT_PATH = "/api/interviews/{interviewSessionId}/transcript";

    @Autowired private MockMvc mockMvc;

    @MockitoBean private InterviewReportService interviewReportService;
    @MockitoBean private InterviewFlowService interviewFlowService;
    @MockitoBean private InterviewAnswerVoiceService interviewAnswerVoiceService;
    @MockitoBean private InterviewHistoryService interviewHistoryService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean private CookieProvider cookieProvider;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("리포트 목록 성공 시 200과 공고 ID·회사명·포지션명·횟수·최근 세션 ID를 snake_case로 반환한다")
    void listInterviewReports_Success() throws Exception {
        // given
        UUID latest = UUID.randomUUID();
        given(interviewReportService.listReports(APPLICANT_PUBLIC_ID)).willReturn(List.of(
                new InterviewReportSummaryResponseDTO(POSTING_PUBLIC_ID, "카카오페이", "AI 서비스 기획", 2, latest)));

        // when, then
        mockMvc.perform(get(LIST_PATH).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].posting_public_id").value(POSTING_PUBLIC_ID))
                .andExpect(jsonPath("$.data[0].company_name").value("카카오페이"))
                .andExpect(jsonPath("$.data[0].position_name").value("AI 서비스 기획"))
                .andExpect(jsonPath("$.data[0].interview_count").value(2))
                .andExpect(jsonPath("$.data[0].latest_interview_session_id").value(latest.toString()));
    }

    @Test
    @DisplayName("리포트 상세 성공 시 200과 스킬핏·컬처핏을 snake_case로 반환한다")
    void getInterviewReport_Success() throws Exception {
        // given
        UUID sessionId = UUID.randomUUID();
        given(interviewReportService.getReport(APPLICANT_PUBLIC_ID, sessionId)).willReturn(
                new InterviewReportDetailResponseDTO(
                        sessionId, POSTING_PUBLIC_ID, LocalDateTime.of(2026, 12, 6, 10, 0),
                        new InterviewReportDetailResponseDTO.SkillFit(
                                88,
                                List.of(new InterviewReportDetailResponseDTO.Competency(
                                        "learning", "성장가능성", 80, "학습 과정을 구체적으로 설명했습니다.",
                                        List.of("S_01_00"))),
                                "가장 높게 평가된 역량은 성장가능성(80%)입니다.",
                                new InterviewReportDetailResponseDTO.TechnicalAccuracy(4, "개념을 정확하게 설명했습니다."),
                                List.of("Jira")),
                        new InterviewReportDetailResponseDTO.CultureFit(
                                "공격적 혁신가",
                                "명확한 목표가 주어지면 빠르게 행동하는 지원자입니다.",
                                List.of(new InterviewReportDetailResponseDTO.AxisScore("openness_to_change", "자율·혁신", 84)),
                                List.of(new InterviewReportDetailResponseDTO.AxisDetail("openness_to_change", "자율·혁신", 84,
                                        List.of(new InterviewReportDetailResponseDTO.SubTrait("자기방향", 88)))))));

        // when, then
        mockMvc.perform(get(REPORT_PATH, sessionId).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.interview_session_id").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.posting_public_id").value(POSTING_PUBLIC_ID))
                .andExpect(jsonPath("$.data.started_at").value("2026-12-06T10:00:00"))
                .andExpect(jsonPath("$.data.skill_fit.overall_score").value(88))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].key").value("learning"))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].name").value("성장가능성"))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].percentage").value(80))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].description").value("학습 과정을 구체적으로 설명했습니다."))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].evidence_question_codes[0]").value("S_01_00"))
                .andExpect(jsonPath("$.data.skill_fit.competency_summary").value("가장 높게 평가된 역량은 성장가능성(80%)입니다."))
                .andExpect(jsonPath("$.data.skill_fit.technical_accuracy.level").value(4))
                .andExpect(jsonPath("$.data.skill_fit.technical_accuracy.description").value("개념을 정확하게 설명했습니다."))
                .andExpect(jsonPath("$.data.skill_fit.skill_tags[0]").value("Jira"))
                .andExpect(jsonPath("$.data.culture_fit.culturefit_style").value("공격적 혁신가"))
                .andExpect(jsonPath("$.data.culture_fit.culturefit_style_description")
                        .value("명확한 목표가 주어지면 빠르게 행동하는 지원자입니다."))
                .andExpect(jsonPath("$.data.culture_fit.top_two_axes[0].name").value("자율·혁신"))
                .andExpect(jsonPath("$.data.culture_fit.axes[0].percentage").value(84))
                .andExpect(jsonPath("$.data.culture_fit.axes[0].sub_traits[0].name").value("자기방향"))
                .andExpect(jsonPath("$.data.culture_fit.axes[0].sub_traits[0].percentage").value(88));
    }

    @Test
    @DisplayName("리포트 상세: 값이 없는 총점·기술 정확성 등급은 null로, 근거 질문 코드가 없으면 빈 배열로 내보낸다")
    void getInterviewReport_SerializesNullsAndEmptyArrays() throws Exception {
        // given
        UUID sessionId = UUID.randomUUID();
        given(interviewReportService.getReport(APPLICANT_PUBLIC_ID, sessionId)).willReturn(
                new InterviewReportDetailResponseDTO(
                        sessionId, null, LocalDateTime.of(2026, 12, 6, 10, 0),
                        new InterviewReportDetailResponseDTO.SkillFit(
                                null,
                                List.of(new InterviewReportDetailResponseDTO.Competency(
                                        "logic", "논리성", 60, null, List.of())),
                                null,
                                new InterviewReportDetailResponseDTO.TechnicalAccuracy(null, "측정하지 못했습니다."),
                                List.of()),
                        new InterviewReportDetailResponseDTO.CultureFit(null, null, List.of(), List.of())));

        // when, then
        mockMvc.perform(get(REPORT_PATH, sessionId).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.skill_fit.overall_score").value(nullValue()))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].description").value(nullValue()))
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].evidence_question_codes").isArray())
                .andExpect(jsonPath("$.data.skill_fit.competencies[0].evidence_question_codes").isEmpty())
                .andExpect(jsonPath("$.data.skill_fit.competency_summary").value(nullValue()))
                .andExpect(jsonPath("$.data.skill_fit.technical_accuracy.level").value(nullValue()))
                .andExpect(jsonPath("$.data.skill_fit.technical_accuracy.description").value("측정하지 못했습니다."))
                .andExpect(jsonPath("$.data.culture_fit.culturefit_style_description").value(nullValue()));
    }

    @Test
    @DisplayName("리포트 상세: 없거나 타인 세션은 404 INTERVIEW_SESSION_NOT_FOUND, 리포트가 없으면 404 DETAIL_ANALYSIS_REPORT_NOT_FOUND다")
    void getInterviewReport_NotFound() throws Exception {
        // given
        UUID othersSession = UUID.randomUUID();
        UUID noReportSession = UUID.randomUUID();
        given(interviewReportService.getReport(APPLICANT_PUBLIC_ID, othersSession))
                .willThrow(new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
        given(interviewReportService.getReport(APPLICANT_PUBLIC_ID, noReportSession))
                .willThrow(new BusinessException(ErrorCode.DETAIL_ANALYSIS_REPORT_NOT_FOUND));

        // when, then
        mockMvc.perform(get(REPORT_PATH, othersSession).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("INTERVIEW_SESSION_NOT_FOUND"));
        mockMvc.perform(get(REPORT_PATH, noReportSession).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("DETAIL_ANALYSIS_REPORT_NOT_FOUND"));
    }

    @Test
    @DisplayName("스크립트 성공 시 200과 skill·culture 배열을 반환하고, 타인 세션은 404 INTERVIEW_SESSION_NOT_FOUND다")
    void getInterviewTranscript_SuccessAndNotFound() throws Exception {
        // given
        UUID sessionId = UUID.randomUUID();
        UUID othersSession = UUID.randomUUID();
        given(interviewReportService.getTranscript(APPLICANT_PUBLIC_ID, sessionId)).willReturn(
                new InterviewTranscriptResponseDTO(sessionId,
                        List.of(new InterviewTurnDTO("S_01_00", 1, "기술 질문", "기술 답변")),
                        List.of(new InterviewTurnDTO("C_01_00", 2, "컬처 질문", "컬처 답변"))));
        given(interviewReportService.getTranscript(APPLICANT_PUBLIC_ID, othersSession))
                .willThrow(new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));

        // when, then
        mockMvc.perform(get(TRANSCRIPT_PATH, sessionId).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.interview_session_id").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.skill[0].question_code").value("S_01_00"))
                .andExpect(jsonPath("$.data.skill[0].question").value("기술 질문"))
                .andExpect(jsonPath("$.data.skill[0].answer").value("기술 답변"))
                .andExpect(jsonPath("$.data.culture[0].question_code").value("C_01_00"));
        mockMvc.perform(get(TRANSCRIPT_PATH, othersSession).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("INTERVIEW_SESSION_NOT_FOUND"));
    }

    @Test
    @DisplayName("세 경로 모두 비인증 401 UNAUTHORIZED, 기업 계정 403 FORBIDDEN이고 서비스를 부르지 않는다")
    void rejectsUnauthenticatedAndCompany() throws Exception {
        // given
        UUID sessionId = UUID.randomUUID();

        // when, then
        for (String path : List.of(LIST_PATH, REPORT_PATH, TRANSCRIPT_PATH)) {
            mockMvc.perform(get(path, sessionId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
            mockMvc.perform(get(path, sessionId).with(auth(UserRole.COMPANY)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(interviewReportService);
    }

    private RequestPostProcessor auth(UserRole role) {
        return request -> {
            AuthenticatedPrincipal principal = new AuthenticatedPrincipal(APPLICANT_PUBLIC_ID, role);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
            return request;
        };
    }
}
