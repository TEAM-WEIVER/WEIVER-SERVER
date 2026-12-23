package com.weiver.applicant.domain;

import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.response.WorkExperienceDetailResponseDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateDetailDTO;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.Status;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ResumeItemTest {

    private final Applicant applicant = Applicant.builder().email("a@weiver.com").build();
    private final Resume master = Resume.master(applicant);
    private final Resume application = Resume.application(applicant,
            ApplicantJobPosting.builder().applicant(applicant).build());

    @Test
    @DisplayName("학력 생성·수정·복사는 모든 필드를 옮기고 applicant는 이력서의 구직자로 맞춘다")
    void education_CreateUpdateCopy() {
        // given
        Education education = Education.create(master, new EducationItemRequestDTO(Degree.BACHELOR, "한양대", "컴공",
                new BigDecimal("4.10"), new BigDecimal("4.5"), YearMonth.of(2020, 3), null, Status.ACTIVE));

        // when
        education.update(new EducationItemRequestDTO(Degree.MASTER, "카이스트", "전산", null, null,
                YearMonth.of(2021, 3), YearMonth.of(2023, 2), Status.GRADUATED));
        Education copy = education.copyTo(application);

        // then
        assertThat(education.getResume()).isSameAs(master);
        assertThat(education.getApplicant()).isSameAs(applicant);
        assertThat(education.getGpa()).isNull();
        assertThat(education.getGpaScale()).isNull();
        assertThat(copy.getResume()).isSameAs(application);
        assertThat(copy.getApplicant()).isSameAs(applicant);
        assertThat(copy).usingRecursiveComparison()
                .ignoringFields("resume", "educationId").isEqualTo(education);
    }

    @Test
    @DisplayName("경력 생성·복사는 재직 상태와 인정 여부(기본 true)를 담는다")
    void workExperience_CreateCopy() {
        // given
        WorkExperience experience = WorkExperience.create(master, new WorkExperienceItemRequestDTO("회사", "사원",
                EmploymentType.PART_TIME, EmploymentStatus.RESIGNED, YearMonth.of(2020, 1),
                YearMonth.of(2020, 6), "업무", null));

        // when
        WorkExperience copy = experience.copyTo(application);

        // then
        assertThat(experience.getEmploymentStatus()).isEqualTo(EmploymentStatus.RESIGNED);
        assertThat(experience.isRecognized()).isTrue();
        assertThat(experience.getApplicant()).isSameAs(applicant);
        assertThat(copy).usingRecursiveComparison()
                .ignoringFields("resume", "experienceId").isEqualTo(experience);
        assertThat(copy.getResume()).isSameAs(application);
    }

    @Test
    @DisplayName("월중 날짜로 저장된 기존 경력은 레거시 응답에서 yyyy-MM-dd, 이력서 응답에서 yyyy-MM이다")
    void workExperience_DateFormatPerApi() {
        // given
        WorkExperience experience = WorkExperience.create(master, new WorkExperienceItemRequestDTO("회사", "사원",
                EmploymentType.FULL_TIME, EmploymentStatus.EMPLOYED, YearMonth.of(2020, 1), null, "업무", true));
        assertThat(experience.getStartDate()).isEqualTo(LocalDate.of(2020, 1, 1));

        // when: 레거시 온보딩은 일자까지 저장한다
        experience.updateWorkExperience(new WorkExperienceUpdateDetailDTO(1L, "회사", LocalDate.of(2020, 1, 20),
                LocalDate.of(2021, 3, 15), EmploymentType.FULL_TIME, "사원", "업무", true));

        // then
        assertThat(WorkExperienceDetailResponseDTO.from(experience).startDate()).isEqualTo("2020-01-20");
        assertThat(WorkExperienceDetailResponseDTO.from(experience).endDate()).isEqualTo("2021-03-15");
        assertThat(WorkExperienceDetailResponseDTO.fromResume(experience).startDate()).isEqualTo("2020-01");
        assertThat(WorkExperienceDetailResponseDTO.fromResume(experience).endDate()).isEqualTo("2021-03");
    }

    @Test
    @DisplayName("기존 경로로 수정한 경력은 퇴사일로 재직 상태를 파생한다")
    void workExperience_LegacyUpdateDerivesStatus() {
        // given
        WorkExperience experience = WorkExperience.create(master, new WorkExperienceItemRequestDTO("회사", "사원",
                EmploymentType.FULL_TIME, EmploymentStatus.EMPLOYED, YearMonth.of(2020, 1), null, "업무", true));

        // when
        experience.updateWorkExperience(new WorkExperienceUpdateDetailDTO(1L, "회사", LocalDate.of(2020, 1, 1),
                LocalDate.of(2021, 1, 1), EmploymentType.FULL_TIME, "사원", "업무", true));

        // then
        assertThat(experience.getEmploymentStatus()).isEqualTo(EmploymentStatus.RESIGNED);
    }

    @Test
    @DisplayName("자격증은 발급처·점수 없이 만들 수 있고 빈 문자열은 null로 저장한다")
    void certificate_OptionalFields() {
        // given
        Certificate certificate = Certificate.create(master,
                new CertificateItemRequestDTO("토익", LocalDate.of(2024, 1, 1), " ", null));

        // when
        certificate.update(new CertificateItemRequestDTO("토익", LocalDate.of(2024, 1, 1), "ETS", "900"));
        Certificate copy = certificate.copyTo(application);

        // then
        assertThat(copy.getIssuer()).isEqualTo("ETS");
        assertThat(copy.getScoreOrGrade()).isEqualTo("900");
        assertThat(Certificate.create(master,
                new CertificateItemRequestDTO("토익", LocalDate.of(2024, 1, 1), " ", "")).getIssuer()).isNull();
        assertThat(copy.getResume()).isSameAs(application);
    }

    @Test
    @DisplayName("수상은 설명까지 저장하고 복사한다")
    void award_CreateCopy() {
        // given
        Award award = Award.create(master,
                new AwardItemRequestDTO("최우수상", "기관", LocalDate.of(2024, 5, 1), "설명"));

        // when
        Award copy = award.copyTo(application);

        // then
        assertThat(award.getDescription()).isEqualTo("설명");
        assertThat(copy).usingRecursiveComparison().ignoringFields("resume", "awardId").isEqualTo(award);
    }
}
