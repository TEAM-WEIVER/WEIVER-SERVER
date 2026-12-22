package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.ResumeRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.applicant.type.ResumeType;
import com.weiver.applicant.type.Status;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/**
 * ResumeService 단위 테스트. 공고 소유 확인(#230 ApplicantJobPostingService)은 mock으로 대체한다.
 * 실제 #230 코드와의 통합은 ResumeServiceIntegrationTest·ResumeHttpTest가 확인한다.
 */
@ExtendWith(MockitoExtension.class)
class ResumeServiceTest {

    private static final String APPLICANT_ID = "applicant-public-id";
    private static final String POSTING_ID = "posting-public-id";

    @Mock private ResumeRepository resumeRepository;
    @Mock private ApplicantProvider applicantProvider;
    @Mock private ApplicantJobPostingService applicantJobPostingService;
    @Mock private EducationRepository educationRepository;
    @Mock private WorkExperienceRepository workExperienceRepository;
    @Mock private CertificateRepository certificateRepository;
    @Mock private AwardRepository awardRepository;
    @InjectMocks private ResumeService resumeService;

    @Captor private ArgumentCaptor<List<Education>> educationCaptor;

    private final Applicant applicant = applicant();
    private final ApplicantJobPosting posting = ApplicantJobPosting.builder()
            .applicant(applicant).publicId(POSTING_ID).build();

    private static Applicant applicant() {
        Applicant applicant = Applicant.builder().email("a@weiver.com").publicId(APPLICANT_ID).build();
        ReflectionTestUtils.setField(applicant, "applicantId", 10L);
        return applicant;
    }

    @Test
    @DisplayName("마스터가 없으면 행을 만들지 않고 네 목록이 빈 마스터 응답을 돌려준다")
    void getMasterResume_WithoutMaster_ReturnsEmptyWithoutInsert() {
        // given
        given(applicantProvider.findByPublicId(APPLICANT_ID)).willReturn(applicant);
        given(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER)).willReturn(Optional.empty());

        // when
        ResumeResponseDTO response = resumeService.getMasterResume(APPLICANT_ID);

        // then
        assertThat(response.resumeType()).isEqualTo("MASTER");
        assertThat(response.postingPublicId()).isNull();
        assertThat(response.educations()).isEmpty();
        assertThat(response.workExperiences()).isEmpty();
        assertThat(response.certificates()).isEmpty();
        assertThat(response.awards()).isEmpty();
        then(resumeRepository).should(never()).insertMasterIfAbsent(any(), any());
        then(resumeRepository).should(never()).save(any());
    }

    @Test
    @DisplayName("마스터 지연 생성은 ON CONFLICT 삽입 후 재조회한 마스터를 돌려준다")
    void getOrCreateMaster_InsertsThenReloads() {
        // given
        Resume master = Resume.master(applicant);
        given(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER))
                .willReturn(Optional.empty(), Optional.of(master));

        // when
        Resume result = resumeService.getOrCreateMaster(applicant);

        // then
        assertThat(result).isSameAs(master);
        then(resumeRepository).should().insertMasterIfAbsent(eq(10L), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("마스터가 이미 있으면 삽입하지 않는다")
    void getOrCreateMaster_Existing_NoInsert() {
        // given
        Resume master = Resume.master(applicant);
        given(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER)).willReturn(Optional.of(master));

        // when
        Resume result = resumeService.getOrCreateMaster(applicant);

        // then
        assertThat(result).isSameAs(master);
        then(resumeRepository).should(never()).insertMasterIfAbsent(any(), any());
    }

    @Test
    @DisplayName("공고 소유 확인이 실패하면 JOB_POSTING_NOT_FOUND를 그대로 전파한다")
    void requireApplicationResume_ForeignPosting_JobPostingNotFound() {
        // given
        given(applicantJobPostingService.requireOwnedPosting(APPLICANT_ID, POSTING_ID))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        // when & then
        assertThatThrownBy(() -> resumeService.requireApplicationResume(APPLICANT_ID, POSTING_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
    }

    @Test
    @DisplayName("공고는 내 것이지만 공고별 이력서가 없으면 RESUME_NOT_FOUND다")
    void requireApplicationResume_NoResume_ResumeNotFound() {
        // given
        given(applicantJobPostingService.requireOwnedPosting(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.findByJobPosting(posting)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> resumeService.getApplicationResume(APPLICANT_ID, POSTING_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_NOT_FOUND);
    }

    @Test
    @DisplayName("공고별 이력서 조회는 공고 공개 ID와 네 항목을 담아 돌려준다")
    void getApplicationResume_ReturnsItems() {
        // given
        Resume resume = Resume.application(applicant, posting);
        given(applicantJobPostingService.requireOwnedPosting(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.findByJobPosting(posting)).willReturn(Optional.of(resume));
        given(educationRepository.findAllByResumeOrderByEducationIdAsc(resume))
                .willReturn(List.of(Education.create(resume, educationDto())));

        // when
        ResumeResponseDTO response = resumeService.getApplicationResume(APPLICANT_ID, POSTING_ID);

        // then
        assertThat(response.resumeType()).isEqualTo("APPLICATION");
        assertThat(response.postingPublicId()).isEqualTo(POSTING_ID);
        assertThat(response.educations()).extracting("schoolName").containsExactly("한양대");
    }

    @Test
    @DisplayName("공고 편집 잠금(분석 진행 중·서류 분석 완료)에 걸리면 그 409를 그대로 전파하고 저장하지 않는다")
    void createApplicationResume_Locked_Conflict() {
        // given
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID))
                .willThrow(new BusinessException(ErrorCode.POSTING_DOCUMENTS_LOCKED));

        // when & then
        assertThatThrownBy(() -> resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID,
                new ResumeCreateRequestDTO(ResumeSource.MASTER)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.POSTING_DOCUMENTS_LOCKED);
        then(resumeRepository).should(never()).saveAndFlush(any());
        then(resumeRepository).should(never()).findByApplicantAndResumeType(any(), any());
    }

    @Test
    @DisplayName("이미 공고별 이력서가 있으면 RESUME_ALREADY_EXISTS(409)로 거부하고 저장하지 않는다")
    void createApplicationResume_Existing_Conflict() {
        // given
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.existsByJobPosting(posting)).willReturn(true);

        // when & then
        assertThatThrownBy(() -> resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID,
                new ResumeCreateRequestDTO(ResumeSource.EMPTY)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_ALREADY_EXISTS);
        then(resumeRepository).should(never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("동시 생성의 패자는 유일 제약 위반을 RESUME_ALREADY_EXISTS로 바꿔 받는다")
    void createApplicationResume_UniqueViolation_Conflict() {
        // given
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.existsByJobPosting(posting)).willReturn(false);
        given(resumeRepository.saveAndFlush(any(Resume.class))).willThrow(new DataIntegrityViolationException("dup"));

        // when & then
        assertThatThrownBy(() -> resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID,
                new ResumeCreateRequestDTO(ResumeSource.EMPTY)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_ALREADY_EXISTS);
    }

    @Test
    @DisplayName("EMPTY로 만들면 항목을 복사하지 않고 마스터도 조회하지 않는다")
    void createApplicationResume_Empty_NoCopy() {
        // given
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.saveAndFlush(any(Resume.class))).willAnswer(invocation -> invocation.getArgument(0));

        // when
        ResumeResponseDTO response = resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID,
                new ResumeCreateRequestDTO(ResumeSource.EMPTY));

        // then
        assertThat(response.resumeType()).isEqualTo("APPLICATION");
        then(resumeRepository).should(never()).findByApplicantAndResumeType(any(), any());
        then(educationRepository).should(never()).saveAll(anyList());
    }

    @Test
    @DisplayName("MASTER로 만들면 마스터 항목을 새 이력서 소속의 새 항목으로 복사한다")
    void createApplicationResume_Master_CopiesItems() {
        // given
        Resume master = Resume.master(applicant);
        Education original = Education.create(master, educationDto());
        ReflectionTestUtils.setField(original, "educationId", 1L);
        Award award = Award.create(master, new AwardItemRequestDTO("상", "기관", LocalDate.of(2024, 1, 1), "설명"));
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.saveAndFlush(any(Resume.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER)).willReturn(Optional.of(master));
        given(educationRepository.findAllByResumeOrderByEducationIdAsc(master)).willReturn(List.of(original));
        given(awardRepository.findAllByResumeOrderByAwardIdAsc(master)).willReturn(List.of(award));

        // when
        resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID, new ResumeCreateRequestDTO(ResumeSource.MASTER));

        // then
        then(educationRepository).should().saveAll(educationCaptor.capture());
        Education copy = educationCaptor.getValue().get(0);
        assertThat(copy).isNotSameAs(original);
        assertThat(copy.getEducationId()).isNull();
        assertThat(copy.getResume().getResumeType()).isEqualTo(ResumeType.APPLICATION);
        assertThat(copy.getApplicant()).isSameAs(applicant);
        assertThat(copy.getSchoolName()).isEqualTo("한양대");
        then(awardRepository).should().saveAll(anyList());
    }

    @Test
    @DisplayName("MASTER로 만들 때 마스터가 없으면 항목 없이 만들고 마스터를 생성하지 않는다")
    void createApplicationResume_MasterMissing_NoMasterCreated() {
        // given
        given(applicantJobPostingService.requireOwnedPostingForDocumentEdit(APPLICANT_ID, POSTING_ID)).willReturn(posting);
        given(resumeRepository.saveAndFlush(any(Resume.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER)).willReturn(Optional.empty());

        // when
        resumeService.createApplicationResume(APPLICANT_ID, POSTING_ID, new ResumeCreateRequestDTO(ResumeSource.MASTER));

        // then
        then(resumeRepository).should(never()).insertMasterIfAbsent(any(), any());
        then(educationRepository).should(never()).saveAll(anyList());
    }

    private EducationItemRequestDTO educationDto() {
        return new EducationItemRequestDTO(Degree.BACHELOR, "한양대", "컴공", null, null,
                YearMonth.of(2020, 3), null, Status.ACTIVE);
    }
}
