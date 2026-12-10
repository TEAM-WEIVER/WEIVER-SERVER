package com.weiver.interview.controller;

import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.service.InterviewHistoryService;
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

@WebMvcTest(PostingInterviewController.class)
@AutoConfigureMockMvc(addFilters = false)
class PostingInterviewControllerTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final String PATH = "/api/job-postings/{postingPublicId}/interviews";

    @Autowired private MockMvc mockMvc;

    @MockitoBean private InterviewHistoryService interviewHistoryService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean private CookieProvider cookieProvider;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("V4: 공고별 세션 목록 성공 시 200과 interview_session_id·started_at·status 배열을 반환한다")
    void listPostingInterviews_Success() throws Exception {
        // given
        UUID newer = UUID.randomUUID();
        UUID older = UUID.randomUUID();
        given(interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willReturn(List.of(
                new InterviewSessionSummaryResponseDTO(newer, LocalDateTime.of(2026, 12, 6, 11, 0), "QUESTION_READY", null),
                new InterviewSessionSummaryResponseDTO(older, LocalDateTime.of(2026, 12, 6, 10, 0), "REPORT_COMPLETED", 85)));

        // when, then
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].interview_session_id").value(newer.toString()))
                .andExpect(jsonPath("$.data[0].started_at").value("2026-12-06T11:00:00"))
                .andExpect(jsonPath("$.data[0].status").value("QUESTION_READY"))
                .andExpect(jsonPath("$.data[0].overall_score").value(nullValue()))
                .andExpect(jsonPath("$.data[1].interview_session_id").value(older.toString()))
                .andExpect(jsonPath("$.data[1].overall_score").value(85));
    }

    @Test
    @DisplayName("V4: 세션이 없으면 200과 빈 배열이다")
    void listPostingInterviews_Empty() throws Exception {
        given(interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willReturn(List.of());

        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("V4: 비인증 401 UNAUTHORIZED, 기업 계정 403 FORBIDDEN이고 서비스를 부르지 않는다")
    void listPostingInterviews_RejectsUnauthenticatedAndCompany() throws Exception {
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.COMPANY)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(interviewHistoryService);
    }

    @Test
    @DisplayName("V4: 타인·미존재 공고면 404 JOB_POSTING_NOT_FOUND다")
    void listPostingInterviews_NotFound() throws Exception {
        given(interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("JOB_POSTING_NOT_FOUND"));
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
