package com.weiver.jobposting.service;

import com.weiver.company.domain.Company;
import com.weiver.company.repository.CompanyRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.EmailTemplate;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.dto.request.JobPostingRequestDTO;
import com.weiver.jobposting.dto.request.JobPostingUpdateDTO;
import com.weiver.jobposting.event.JobPostingEventService;
import com.weiver.jobposting.repository.EmailTemplateRepository;
import com.weiver.jobposting.repository.JobPostingRepository;
import com.weiver.jobposting.type.JobPostingStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class JobPostingWriteServiceTest {

    @InjectMocks
    private JobPostingWriteService jobPostingWriteService;

    @Mock private CompanyRepository companyRepository;
    @Mock private JobPostingRepository jobPostingRepository;
    @Mock private EmailTemplateRepository emailTemplateRepository;
    @Mock private JobPostingEventService jobPostingEventService;

    private static final String PUBLIC_ID = "2222";
    private static final Long JD_ID = 100L;
    private static final String NEW_BANNER_URL = "https://s3.url/email-banners/new.png";
    private static final String OLD_BANNER_URL = "https://s3.url/email-banners/old.png";

    // ===================== 생성 =====================

    @Test
    @DisplayName("생성: 임시저장이면 DRAFT로 저장하고 JD 분석 요청을 발행하지 않는다")
    void createJobPosting_Draft_SavesWithoutJdAnalysis() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        Company company = mock(Company.class);
        JobPosting jobPosting = mock(JobPosting.class);
        EmailTemplate emailTemplate = mock(EmailTemplate.class);
        given(companyRepository.findByPublicId(PUBLIC_ID)).willReturn(Optional.of(company));
        given(requestDTO.toJobPosting(company, JobPostingStatus.DRAFT)).willReturn(jobPosting);
        given(jobPostingRepository.save(jobPosting)).willReturn(jobPosting);
        given(requestDTO.toEmailTemplate(jobPosting, null)).willReturn(emailTemplate);

        // when
        jobPostingWriteService.createJobPosting(PUBLIC_ID, requestDTO, true, null);

        // then
        verify(jobPostingRepository).save(jobPosting);
        verify(emailTemplateRepository).save(emailTemplate);
        verifyNoInteractions(jobPostingEventService);
    }

    @Test
    @DisplayName("생성: 임시저장이 아니면 ACTIVE로 저장하고, 배너 URL을 템플릿에 넣고, JD 분석 요청을 발행한다")
    void createJobPosting_Active_SavesBannerAndRequestsJdAnalysis() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        Company company = mock(Company.class);
        JobPosting jobPosting = mock(JobPosting.class);
        EmailTemplate emailTemplate = mock(EmailTemplate.class);
        given(companyRepository.findByPublicId(PUBLIC_ID)).willReturn(Optional.of(company));
        given(requestDTO.toJobPosting(company, JobPostingStatus.ACTIVE)).willReturn(jobPosting);
        given(jobPostingRepository.save(jobPosting)).willReturn(jobPosting);
        given(requestDTO.toEmailTemplate(jobPosting, NEW_BANNER_URL)).willReturn(emailTemplate);

        // when
        jobPostingWriteService.createJobPosting(PUBLIC_ID, requestDTO, false, NEW_BANNER_URL);

        // then
        verify(emailTemplateRepository).save(emailTemplate);
        verify(jobPostingEventService).publishJdAnalysisRequested(jobPosting);
    }

    @Test
    @DisplayName("생성 실패: 회사가 없으면 COMPANY_NOT_FOUND 예외가 발생하고 아무것도 저장하지 않는다")
    void createJobPosting_CompanyNotFound() {
        // given
        given(companyRepository.findByPublicId(PUBLIC_ID)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> jobPostingWriteService.createJobPosting(
                PUBLIC_ID, mock(JobPostingRequestDTO.class), false, null))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.COMPANY_NOT_FOUND);
        verifyNoInteractions(jobPostingRepository, emailTemplateRepository, jobPostingEventService);
    }

    // ===================== 수정 권한 =====================

    @Test
    @DisplayName("수정 권한 확인 실패: 공고(이메일 템플릿)가 없으면 EMAIL_NOT_FOUND 예외가 발생한다")
    void verifyUpdatable_NotFound() {
        // given
        given(emailTemplateRepository.findWithJobPostingByJdId(JD_ID)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> jobPostingWriteService.verifyUpdatable(JD_ID, PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.EMAIL_NOT_FOUND);
    }

    @Test
    @DisplayName("수정 권한 확인 실패: 다른 회사의 공고면 FORBIDDEN 예외가 발생한다")
    void verifyUpdatable_OtherCompany_Forbidden() {
        // given
        givenTemplateOwnedBy("1111");

        // when & then
        assertThatThrownBy(() -> jobPostingWriteService.verifyUpdatable(JD_ID, PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("공고 수정 권한이 없습니다")
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    @DisplayName("수정 실패: 다른 회사의 공고면 FORBIDDEN 예외가 발생하고 공고를 바꾸지 않는다")
    void updateJobPosting_OtherCompany_Forbidden() {
        // given
        Owned owned = givenTemplateOwnedBy("1111");

        // when & then
        assertThatThrownBy(() -> jobPostingWriteService.updateJobPosting(
                JD_ID, PUBLIC_ID, mock(JobPostingUpdateDTO.class), NEW_BANNER_URL))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN);
        verify(owned.jobPosting(), never()).updateJobPosting(any());
        verify(owned.emailTemplate(), never()).updateEmailTemplate(any(), any());
    }

    // ===================== 배너 결정 =====================

    @Test
    @DisplayName("수정: 새 배너가 있으면 새 배너로 바꾸고, 커밋 뒤 지울 기존 배너 URL을 돌려준다")
    void updateJobPosting_NewBanner_ReturnsReplacedBanner() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.emailTemplate().getEmailBannerUrl()).willReturn(OLD_BANNER_URL);
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);

        // when
        String replaced = jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, NEW_BANNER_URL);

        // then
        verify(owned.jobPosting()).updateJobPosting(updateDTO);
        verify(owned.emailTemplate()).updateEmailTemplate(updateDTO, NEW_BANNER_URL);
        assertThat(replaced).isEqualTo(OLD_BANNER_URL);
    }

    @Test
    @DisplayName("수정: 삭제 플래그가 있으면 배너를 비우고, 커밋 뒤 지울 기존 배너 URL을 돌려준다")
    void updateJobPosting_DeleteFlag_ClearsBannerAndReturnsPrevious() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.emailTemplate().getEmailBannerUrl()).willReturn(OLD_BANNER_URL);
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        given(updateDTO.isEmailBannerDeleted()).willReturn(true);

        // when
        String replaced = jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verify(owned.emailTemplate()).updateEmailTemplate(updateDTO, null);
        assertThat(replaced).isEqualTo(OLD_BANNER_URL);
    }

    @Test
    @DisplayName("수정: 삭제 플래그가 있어도 기존 배너가 없으면 지울 URL이 없다")
    void updateJobPosting_DeleteFlagWithoutPrevious_ReturnsNull() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        given(updateDTO.isEmailBannerDeleted()).willReturn(true);

        // when
        String replaced = jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verify(owned.emailTemplate()).updateEmailTemplate(updateDTO, null);
        assertThat(replaced).isNull();
    }

    @Test
    @DisplayName("수정: 배너 변경이 없으면 기존 배너를 유지하고 지울 URL이 없다")
    void updateJobPosting_NoBannerChange_KeepsPrevious() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.emailTemplate().getEmailBannerUrl()).willReturn(OLD_BANNER_URL);
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);

        // when
        String replaced = jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verify(owned.emailTemplate()).updateEmailTemplate(updateDTO, OLD_BANNER_URL);
        assertThat(replaced).isNull();
    }

    // ===================== JD 분석 요청 =====================

    @Test
    @DisplayName("수정: ACTIVE 공고의 분석 대상 내용이 바뀌면 JD 분석 요청을 발행한다")
    void updateJobPosting_ActiveChanged_RequestsJdAnalysis() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.jobPosting().getStatus()).willReturn(JobPostingStatus.ACTIVE);
        given(owned.jobPosting().getTitle()).willReturn("기존 제목");
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        given(updateDTO.title()).willReturn("새 제목");

        // when
        jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verify(jobPostingEventService).publishJdAnalysisRequested(owned.jobPosting());
    }

    @Test
    @DisplayName("수정: ACTIVE 공고라도 분석 대상 내용이 같으면 JD 분석 요청을 발행하지 않는다")
    void updateJobPosting_ActiveUnchanged_NoJdAnalysis() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.jobPosting().getStatus()).willReturn(JobPostingStatus.ACTIVE);

        // when
        jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, mock(JobPostingUpdateDTO.class), null);

        // then
        verifyNoInteractions(jobPostingEventService);
    }

    @Test
    @DisplayName("수정: 임시저장(DRAFT) 공고는 내용이 바뀌어도 JD 분석 요청을 발행하지 않는다")
    void updateJobPosting_Draft_NoJdAnalysis() {
        // given
        Owned owned = givenTemplateOwnedBy(PUBLIC_ID);
        given(owned.jobPosting().getStatus()).willReturn(JobPostingStatus.DRAFT);
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);

        // when
        jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verifyNoInteractions(jobPostingEventService);
    }

    private record Owned(EmailTemplate emailTemplate, JobPosting jobPosting) {
    }

    private Owned givenTemplateOwnedBy(String ownerPublicId) {
        EmailTemplate emailTemplate = mock(EmailTemplate.class);
        JobPosting jobPosting = mock(JobPosting.class);
        Company company = mock(Company.class);
        given(emailTemplateRepository.findWithJobPostingByJdId(JD_ID)).willReturn(Optional.of(emailTemplate));
        given(emailTemplate.getJobPosting()).willReturn(jobPosting);
        given(jobPosting.getCompany()).willReturn(company);
        given(company.getPublicId()).willReturn(ownerPublicId);
        return new Owned(emailTemplate, jobPosting);
    }
}
