package com.weiver.jobposting.controller;

import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingNoteResponseDTO;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ApplicantJobPostingController.class)
@AutoConfigureMockMvc(addFilters = false)
class ApplicantJobPostingNoteControllerTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final String PATH = "/api/job-postings/{postingPublicId}/note";

    @Autowired private MockMvc mockMvc;

    @MockitoBean private ApplicantJobPostingService service;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean private CookieProvider cookieProvider;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("노트 조회 성공 시 200과 note를 반환하고, 저장한 노트가 없으면 note는 null이다")
    void getNote_Success() throws Exception {
        // given
        given(service.getNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willReturn(new ApplicantJobPostingNoteResponseDTO("협업 경험 답변 보완"))
                .willReturn(new ApplicantJobPostingNoteResponseDTO(null));

        // when, then
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.data.note").value("협업 경험 답변 보완"));
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.note").value(nullValue()));
    }

    @Test
    @DisplayName("노트 저장 성공 시 200과 저장된 note를 반환한다")
    void updateNote_Success() throws Exception {
        // given
        given(service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID, new ApplicantJobPostingNoteRequestDTO("새 노트")))
                .willReturn(new ApplicantJobPostingNoteResponseDTO("새 노트"));

        // when, then
        mockMvc.perform(put(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"새 노트\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.note").value("새 노트"));
    }

    @Test
    @DisplayName("노트가 1000자를 넘으면 400 VALIDATION_FAILED이고 서비스를 부르지 않는다")
    void updateNote_RejectsTooLongNote() throws Exception {
        // given
        String tooLongNote = "가".repeat(1001);

        // when, then
        mockMvc.perform(put(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"" + tooLongNote + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("타인·미존재 공고면 조회·저장 모두 404 JOB_POSTING_NOT_FOUND다")
    void note_NotFound() throws Exception {
        // given
        given(service.getNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
        given(service.updateNote(eq(APPLICANT_PUBLIC_ID), eq(POSTING_PUBLIC_ID), any()))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        // when, then
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("JOB_POSTING_NOT_FOUND"));
        mockMvc.perform(put(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"노트\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("JOB_POSTING_NOT_FOUND"));
    }

    @Test
    @DisplayName("비인증 401 UNAUTHORIZED, 기업 계정 403 FORBIDDEN이고 서비스를 부르지 않는다")
    void note_RejectsUnauthenticatedAndCompany() throws Exception {
        // given: 인증 정보 없음, 기업 계정

        // when, then
        mockMvc.perform(get(PATH, POSTING_PUBLIC_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(put(PATH, POSTING_PUBLIC_ID).with(auth(UserRole.COMPANY))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"노트\"}"))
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
