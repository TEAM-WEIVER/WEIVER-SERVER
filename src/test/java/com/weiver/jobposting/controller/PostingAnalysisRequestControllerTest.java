package com.weiver.jobposting.controller;

import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.response.PostingAnalysisStartResponseDTO;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PostingAnalysisRequestController.class)
@AutoConfigureMockMvc(addFilters = false)
class PostingAnalysisRequestControllerTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final String PATH = "/api/job-postings/{postingPublicId}/analysis";

    @Autowired private MockMvc mockMvc;

    @MockitoBean private PostingAnalysisRequestService service;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean private CookieProvider cookieProvider;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("JD 단계를 요청하면 202와 요청 단계 JD, 상태 JD_ANALYZING을 돌려준다")
    void request_Jd() throws Exception {
        // given
        given(service.request(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willReturn(PostingAnalysisStartResponseDTO.jd(POSTING_PUBLIC_ID));

        // when, then
        mockMvc.perform(post(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(202))
                .andExpect(jsonPath("$.message").value("분석을 요청했습니다."))
                .andExpect(jsonPath("$.data.postingPublicId").value(POSTING_PUBLIC_ID))
                .andExpect(jsonPath("$.data.requestedStage").value("JD"))
                .andExpect(jsonPath("$.data.analysisStatus").value("JD_ANALYZING"));
    }

    @Test
    @DisplayName("서류 단계를 요청하면 202와 요청 단계 DOCUMENT, 상태 DOCUMENT_ANALYZING을 돌려준다")
    void request_Document() throws Exception {
        // given
        given(service.request(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willReturn(PostingAnalysisStartResponseDTO.document(POSTING_PUBLIC_ID));

        // when, then
        mockMvc.perform(post(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.requestedStage").value("DOCUMENT"))
                .andExpect(jsonPath("$.data.analysisStatus").value("DOCUMENT_ANALYZING"));
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {"JOB_POSTING_NOT_FOUND", "POSTING_DOCUMENTS_INCOMPLETE",
            "POSTING_ANALYSIS_IN_PROGRESS", "POSTING_ANALYSIS_ALREADY_COMPLETED", "POSTING_ANALYSIS_NOT_AVAILABLE"})
    @DisplayName("서비스 거절은 ErrorCode의 HTTP 상태와 errorCode로 응답한다")
    void request_Rejected(ErrorCode code) throws Exception {
        // given
        given(service.request(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willThrow(new BusinessException(code));

        // when, then
        mockMvc.perform(post(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().is(code.httpStatus.value()))
                .andExpect(jsonPath("$.errorCode").value(code.name()));
    }

    @Test
    @DisplayName("409 거절 코드는 모두 CONFLICT다")
    void conflictCodes() {
        for (ErrorCode code : List.of(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS, ErrorCode.POSTING_ANALYSIS_ALREADY_COMPLETED,
                ErrorCode.POSTING_ANALYSIS_NOT_AVAILABLE, ErrorCode.POSTING_JD_LOCKED, ErrorCode.POSTING_DOCUMENTS_LOCKED)) {
            org.assertj.core.api.Assertions.assertThat(code.httpStatus.value()).as(code.name()).isEqualTo(409);
        }
    }

    @Test
    @DisplayName("비인증 401 UNAUTHORIZED, 기업 계정 403 FORBIDDEN이고 서비스를 부르지 않는다")
    void request_RejectsUnauthenticatedAndCompany() throws Exception {
        // when, then
        mockMvc.perform(post(PATH, POSTING_PUBLIC_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(post(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.COMPANY)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(service);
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
