package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.response.EducationDetailResponseDTO;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.Status;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/** ResumeItemService 단위 테스트. 이력서 해석(ResumeService)과 구직자 조회는 mock이다. */
@ExtendWith(MockitoExtension.class)
class ResumeItemServiceTest {

    private static final String APPLICANT_ID = "applicant-public-id";
    private static final String POSTING_ID = "posting-public-id";

    @Mock private ResumeService resumeService;
    @Mock private ApplicantProvider applicantProvider;
    @Mock private EducationRepository educationRepository;
    @Mock private WorkExperienceRepository workExperienceRepository;
    @Mock private CertificateRepository certificateRepository;
    @Mock private AwardRepository awardRepository;
    @InjectMocks private ResumeItemService resumeItemService;

    private final Applicant applicant = Applicant.builder().email("a@weiver.com").publicId(APPLICANT_ID).build();
    private final Resume master = Resume.master(applicant);
    private final Resume application = Resume.application(applicant,
            ApplicantJobPosting.builder().applicant(applicant).publicId(POSTING_ID).build());

    @Test
    @DisplayName("마스터에 학력을 추가하면 마스터를 지연 생성하고 그 마스터 소속으로 저장한다")
    void addEducation_Master_LazyCreatesMaster() {
        // given
        given(applicantProvider.findByPublicId(APPLICANT_ID)).willReturn(applicant);
        given(resumeService.getOrCreateMaster(applicant)).willReturn(master);
        given(educationRepository.save(any(Education.class))).willAnswer(invocation -> {
            Education saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "educationId", 7L);
            return saved;
        });

        // when
        EducationDetailResponseDTO response = resumeItemService.addEducation(ResumeScope.master(APPLICANT_ID), educationDto());

        // then
        assertThat(response.educationId()).isEqualTo(7L);
        assertThat(response.gpaScale()).isEqualTo(4.5);
    }

    @Test
    @DisplayName("공고별 이력서에 항목을 추가할 때 이력서가 없으면 RESUME_NOT_FOUND를 전파하고 저장하지 않는다")
    void addEducation_ApplicationMissing_ResumeNotFound() {
        // given
        given(resumeService.requireApplicationResumeForUpdate(APPLICANT_ID, POSTING_ID))
                .willThrow(new BusinessException(ErrorCode.RESUME_NOT_FOUND));

        // when & then
        assertThatThrownBy(() -> resumeItemService.addEducation(ResumeScope.application(APPLICANT_ID, POSTING_ID), educationDto()))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_NOT_FOUND);
        then(educationRepository).should(never()).save(any());
    }

    @Test
    @DisplayName("다른 이력서 소속 학력을 수정하면 EDUCATION_NOT_FOUND(404)다")
    void updateEducation_OtherResume_NotFound() {
        // given
        given(resumeService.requireApplicationResumeForUpdate(APPLICANT_ID, POSTING_ID)).willReturn(application);
        given(educationRepository.findByEducationIdAndResume(5L, application)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> resumeItemService.updateEducation(
                ResumeScope.application(APPLICANT_ID, POSTING_ID), 5L, educationDto()))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.EDUCATION_NOT_FOUND);
    }

    @Test
    @DisplayName("마스터가 없을 때 마스터 항목 수정·삭제는 마스터를 만들지 않고 항목 NOT_FOUND다")
    void editMaster_WithoutMaster_ItemNotFound() {
        // given
        given(applicantProvider.findByPublicId(APPLICANT_ID)).willReturn(applicant);
        given(resumeService.findMasterForUpdate(applicant)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> resumeItemService.deleteAward(ResumeScope.master(APPLICANT_ID), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.AWARD_NOT_FOUND);
        assertThatThrownBy(() -> resumeItemService.updateCertificate(ResumeScope.master(APPLICANT_ID), 1L,
                new CertificateItemRequestDTO("토익", LocalDate.now(), null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.CERTIFICATION_NOT_FOUND);
        then(resumeService).should(never()).getOrCreateMaster(any());
    }

    @Test
    @DisplayName("경력 수정은 항목 전체 값을 반영하고, 다른 이력서 소속이면 EXPERIENCE_NOT_FOUND다")
    void updateExperience_ReplacesAllValues() {
        // given
        WorkExperience experience = WorkExperience.create(application, experienceDto(EmploymentStatus.EMPLOYED, null));
        given(resumeService.requireApplicationResumeForUpdate(APPLICANT_ID, POSTING_ID)).willReturn(application);
        given(workExperienceRepository.findByExperienceIdAndResume(3L, application)).willReturn(Optional.of(experience));
        given(workExperienceRepository.findByExperienceIdAndResume(4L, application)).willReturn(Optional.empty());
        ResumeScope scope = ResumeScope.application(APPLICANT_ID, POSTING_ID);

        // when
        var response = resumeItemService.updateExperience(scope, 3L,
                experienceDto(EmploymentStatus.RESIGNED, YearMonth.of(2023, 1)));

        // then
        assertThat(response.employmentStatus()).isEqualTo("RESIGNED");
        assertThat(experience.getEndDate()).isEqualTo(LocalDate.of(2023, 1, 1));
        assertThatThrownBy(() -> resumeItemService.updateExperience(scope, 4L,
                experienceDto(EmploymentStatus.EMPLOYED, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.EXPERIENCE_NOT_FOUND);
    }

    @Test
    @DisplayName("항목 삭제는 이력서 소속을 확인한 항목만 지운다")
    void deleteCertificate_DeletesOwnedItem() {
        // given
        Certificate certificate = Certificate.create(master, new CertificateItemRequestDTO("토익", LocalDate.now(), null, null));
        given(applicantProvider.findByPublicId(APPLICANT_ID)).willReturn(applicant);
        given(resumeService.findMasterForUpdate(applicant)).willReturn(Optional.of(master));
        given(certificateRepository.findByCertificateIdAndResume(2L, master)).willReturn(Optional.of(certificate));

        // when
        resumeItemService.deleteCertificate(ResumeScope.master(APPLICANT_ID), 2L);

        // then
        then(certificateRepository).should().delete(certificate);
    }

    @Test
    @DisplayName("수상 추가는 공고별 이력서 소속으로 저장한다")
    void addAward_Application() {
        // given
        given(resumeService.requireApplicationResumeForUpdate(APPLICANT_ID, POSTING_ID)).willReturn(application);
        given(awardRepository.save(any(Award.class))).willAnswer(invocation -> invocation.getArgument(0));

        // when
        var response = resumeItemService.addAward(ResumeScope.application(APPLICANT_ID, POSTING_ID),
                new AwardItemRequestDTO("상", "기관", LocalDate.of(2024, 1, 1), "설명"));

        // then
        assertThat(response.description()).isEqualTo("설명");
    }

    @Test
    @DisplayName("마지막 학력을 지우면 작성 완료가 풀리고, 학력이 남아 있으면 유지된다")
    void deleteEducation_LastOne_MarksIncomplete() {
        // given
        master.updateProgress(false, false, true, true);
        given(applicantProvider.findByPublicId(APPLICANT_ID)).willReturn(applicant);
        given(resumeService.findMasterForUpdate(applicant)).willReturn(Optional.of(master));
        given(educationRepository.findByEducationIdAndResume(any(), any()))
                .willReturn(Optional.of(Education.create(master, educationDto())));
        given(educationRepository.existsByResume(master)).willReturn(true, false);

        // when & then
        resumeItemService.deleteEducation(ResumeScope.master(APPLICANT_ID), 1L);
        assertThat(master.isCompleted()).isTrue();
        resumeItemService.deleteEducation(ResumeScope.master(APPLICANT_ID), 2L);
        assertThat(master.isCompleted()).isFalse();
        assertThat(master.isNoAwardHistory()).isTrue();
    }

    private EducationItemRequestDTO educationDto() {
        return new EducationItemRequestDTO(Degree.BACHELOR, "한양대", "컴공", new BigDecimal("4.0"),
                new BigDecimal("4.5"), YearMonth.of(2020, 3), null, Status.ACTIVE);
    }

    private WorkExperienceItemRequestDTO experienceDto(EmploymentStatus status, YearMonth endDate) {
        return new WorkExperienceItemRequestDTO("회사", "사원", EmploymentType.FULL_TIME, status,
                YearMonth.of(2020, 1), endDate, "업무", true);
    }
}
