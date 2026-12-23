package com.weiver.applicant.controller;

import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.ResumeProgressRequestDTO;
import com.weiver.applicant.dto.response.EducationDetailResponseDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeScope;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.cookie.CookieProvider;
import com.weiver.global.security.jwt.JwtAuthenticationFilter;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({MasterResumeController.class, ApplicationResumeController.class})
@AutoConfigureMockMvc(addFilters = false)
class ResumeControllerTest {

    private static final String APPLICANT_ID = "applicant-public-id";
    private static final String POSTING_ID = "3f1c2a4e-0d3b-4c55-9a0e-5b7d8c9e1f20";
    private static final String APP_RESUME = "/api/job-postings/" + POSTING_ID + "/resume";
    private static final String PROGRESS = "/api/resumes/master/progress";
    private static final String PROGRESS_JSON = """
            {"noCareerHistory":false,"noCertificateHistory":false,"noAwardHistory":true,"completed":true}
            """;
    private static final String EDUCATION_JSON = """
            {"degreeType":"BACHELOR","schoolName":"한양대","major":"컴공","gpa":4.1,"gpaScale":4.5,
             "startDate":"2020-03","status":"ACTIVE"}
            """;

    @Autowired private MockMvc mockMvc;

    @MockitoBean private ResumeService resumeService;
    @MockitoBean private ResumeItemService resumeItemService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private CookieProvider cookieProvider;
    @MockitoBean private JwtAuthenticationFilter jwtAuthenticationFilter;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private RequestPostProcessor auth(UserRole role) {
        return request -> {
            AuthenticatedPrincipal principal = new AuthenticatedPrincipal(APPLICANT_ID, role);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
            return request;
        };
    }

    @Test
    @DisplayName("비인증 요청은 401 UNAUTHORIZED, 기업 계정은 403 FORBIDDEN이다")
    void rejectsUnauthenticatedAndCompany() throws Exception {
        mockMvc.perform(get("/api/resumes/master"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(get(APP_RESUME).with(auth(UserRole.COMPANY)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("마스터 조회는 서비스 응답을 200으로 돌려준다")
    void getMaster_Ok() throws Exception {
        given(resumeService.getMasterResume(APPLICANT_ID)).willReturn(ResumeResponseDTO.emptyMaster());

        mockMvc.perform(get("/api/resumes/master").with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resumeType").value("MASTER"))
                .andExpect(jsonPath("$.data.educations").isEmpty());
    }

    @Test
    @DisplayName("해당 없음·작성 완료 저장은 요청 값을 서비스에 넘기고 이력서를 200으로 돌려준다")
    void updateMasterProgress_Ok() throws Exception {
        given(resumeService.updateMasterProgress(APPLICANT_ID, new ResumeProgressRequestDTO(false, false, true, true)))
                .willReturn(new ResumeResponseDTO("MASTER", null, List.of(), List.of(), List.of(), List.of(),
                        false, false, true, true));

        mockMvc.perform(put(PROGRESS).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content(PROGRESS_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noCareerHistory").value(false))
                .andExpect(jsonPath("$.data.noCertificateHistory").value(false))
                .andExpect(jsonPath("$.data.noAwardHistory").value(true))
                .andExpect(jsonPath("$.data.completed").value(true));
    }

    @Test
    @DisplayName("해당 없음·작성 완료 저장: 비인증 401, 기업 403, 값 누락 400이고 서비스를 부르지 않는다")
    void updateMasterProgress_Rejected() throws Exception {
        mockMvc.perform(put(PROGRESS).contentType(MediaType.APPLICATION_JSON).content(PROGRESS_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
        mockMvc.perform(put(PROGRESS).with(auth(UserRole.COMPANY))
                        .contentType(MediaType.APPLICATION_JSON).content(PROGRESS_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        mockMvc.perform(put(PROGRESS).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"completed\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        then(resumeService).should(never()).updateMasterProgress(any(), any());
    }

    @Test
    @DisplayName("해당 없음·작성 완료 저장 규칙 위반은 409 RESUME_SECTION_NOT_EMPTY, RESUME_INCOMPLETE다")
    void updateMasterProgress_Conflict() throws Exception {
        given(resumeService.updateMasterProgress(eq(APPLICANT_ID), any()))
                .willThrow(new BusinessException(ErrorCode.RESUME_SECTION_NOT_EMPTY))
                .willThrow(new BusinessException(ErrorCode.RESUME_INCOMPLETE));

        for (String errorCode : List.of("RESUME_SECTION_NOT_EMPTY", "RESUME_INCOMPLETE")) {
            mockMvc.perform(put(PROGRESS).with(auth(UserRole.APPLICANT))
                            .contentType(MediaType.APPLICATION_JSON).content(PROGRESS_JSON))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value(errorCode));
        }
    }

    @Test
    @DisplayName("경력 날짜를 yyyy-MM-dd로 보내면 400 MALFORMED_JSON이다")
    void addExperience_FullDate_MalformedJson() throws Exception {
        mockMvc.perform(post("/api/resumes/master/experiences").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"companyName":"회사","position":"사원","employmentType":"PART_TIME",
                                 "employmentStatus":"EMPLOYED","startDate":"2020-01-01","duties":"업무"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_JSON"));
        then(resumeItemService).should(never()).addExperience(any(), any());
    }

    @Test
    @DisplayName("마스터 학력 추가는 201과 생성 항목 ID를 돌려준다")
    void addMasterEducation_Created() throws Exception {
        given(resumeItemService.addEducation(eq(ResumeScope.master(APPLICANT_ID)), any()))
                .willReturn(new EducationDetailResponseDTO(9L, "한양대", "BACHELOR", "컴공", 4.1, "2020-03", null, "ACTIVE", 4.5));

        mockMvc.perform(post("/api/resumes/master/educations").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content(EDUCATION_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.educationId").value(9))
                .andExpect(jsonPath("$.data.gpaScale").value(4.5));
    }

    @Test
    @DisplayName("학점만 있고 만점이 없으면 400 VALIDATION_FAILED이고 서비스를 부르지 않는다")
    void addEducation_InvalidGpa_ValidationFailed() throws Exception {
        mockMvc.perform(post(APP_RESUME + "/educations").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"degreeType":"BACHELOR","schoolName":"한양대","major":"컴공","gpa":4.1,
                                 "startDate":"2020-03","status":"ACTIVE"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        then(resumeItemService).should(never()).addEducation(any(), any());
    }

    @Test
    @DisplayName("재직중 경력에 퇴사일을 넣으면 400 VALIDATION_FAILED다")
    void addExperience_EmployedWithEndDate_ValidationFailed() throws Exception {
        mockMvc.perform(post("/api/resumes/master/experiences").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"companyName":"회사","position":"사원","employmentType":"PART_TIME",
                                 "employmentStatus":"EMPLOYED","startDate":"2020-01","endDate":"2021-01",
                                 "duties":"업무"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("수상 설명이 없으면 400 VALIDATION_FAILED다")
    void addAward_MissingDescription_ValidationFailed() throws Exception {
        mockMvc.perform(post(APP_RESUME + "/awards").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"awardName":"상","issuer":"기관","awardDate":"2024-01-01"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("공고별 이력서 생성: source 누락은 400 VALIDATION_FAILED, 모르는 값은 400 MALFORMED_JSON이다")
    void createApplicationResume_InvalidSource() throws Exception {
        mockMvc.perform(post(APP_RESUME).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        mockMvc.perform(post(APP_RESUME).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"COPY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_JSON"));
        then(resumeService).should(never()).createApplicationResume(any(), any(), any());
    }

    @Test
    @DisplayName("공고별 이력서 생성 성공은 201, 이미 있으면 409 RESUME_ALREADY_EXISTS다")
    void createApplicationResume_CreatedAndConflict() throws Exception {
        given(resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID, new ResumeCreateRequestDTO(ResumeSource.MASTER)))
                .willReturn(new ResumeResponseDTO("APPLICATION", POSTING_ID, List.of(), List.of(), List.of(), List.of(),
                        false, false, false, false))
                .willThrow(new BusinessException(ErrorCode.RESUME_ALREADY_EXISTS));

        mockMvc.perform(post(APP_RESUME).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"MASTER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.postingPublicId").value(POSTING_ID));
        mockMvc.perform(post(APP_RESUME).with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"MASTER\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RESUME_ALREADY_EXISTS"));
    }

    @Test
    @DisplayName("공고별 이력서 조회: 없으면 404 RESUME_NOT_FOUND, 남의 공고면 404 JOB_POSTING_NOT_FOUND다")
    void getApplicationResume_NotFound() throws Exception {
        given(resumeService.getApplicationResume(APPLICANT_ID, POSTING_ID))
                .willThrow(new BusinessException(ErrorCode.RESUME_NOT_FOUND))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        mockMvc.perform(get(APP_RESUME).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESUME_NOT_FOUND"));
        mockMvc.perform(get(APP_RESUME).with(auth(UserRole.APPLICANT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("JOB_POSTING_NOT_FOUND"));
    }

    @Test
    @DisplayName("다른 이력서 소속 항목 수정은 404 EDUCATION_NOT_FOUND다")
    void updateEducation_OtherResume_NotFound() throws Exception {
        given(resumeItemService.updateEducation(eq(ResumeScope.application(APPLICANT_ID, POSTING_ID)), eq(5L), any()))
                .willThrow(new BusinessException(ErrorCode.EDUCATION_NOT_FOUND));

        mockMvc.perform(patch(APP_RESUME + "/educations/5").with(auth(UserRole.APPLICANT))
                        .contentType(MediaType.APPLICATION_JSON).content(EDUCATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EDUCATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("항목 삭제는 200과 빈 data를 돌려준다")
    void deleteCertificate_Ok() throws Exception {
        mockMvc.perform(delete("/api/resumes/master/certificates/3").with(auth(UserRole.APPLICANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
        then(resumeItemService).should().deleteCertificate(ResumeScope.master(APPLICANT_ID), 3L);
    }
}
