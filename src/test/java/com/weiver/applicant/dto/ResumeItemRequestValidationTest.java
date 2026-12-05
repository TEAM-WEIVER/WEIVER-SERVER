package com.weiver.applicant.dto;

import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.Status;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ResumeItemRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private EducationItemRequestDTO education(String gpa, String scale) {
        return new EducationItemRequestDTO(Degree.BACHELOR, "학교", "전공",
                gpa == null ? null : new BigDecimal(gpa), scale == null ? null : new BigDecimal(scale),
                YearMonth.of(2020, 3), null, Status.ACTIVE);
    }

    @Test
    @DisplayName("학력: 학점이 없으면 만점도 없어야 하고, 학점이 있으면 4.3/4.5 만점과 0~만점 범위를 지켜야 한다")
    void education_GpaRules() {
        assertThat(validator.validate(education(null, null))).isEmpty();
        assertThat(validator.validate(education("4.30", "4.3"))).isEmpty();
        assertThat(validator.validate(education("0", "4.5"))).isEmpty();
        assertThat(validator.validate(education("4.0", null))).isNotEmpty();
        assertThat(validator.validate(education(null, "4.5"))).isNotEmpty();
        assertThat(validator.validate(education("3.0", "4.0"))).isNotEmpty();
        assertThat(validator.validate(education("4.4", "4.3"))).isNotEmpty();
        assertThat(validator.validate(education("-0.1", "4.5"))).isNotEmpty();
    }

    @Test
    @DisplayName("학력: 학위·학교·전공·입학·상태는 필수다")
    void education_Required() {
        assertThat(validator.validate(new EducationItemRequestDTO(null, " ", null, null, null, null, null, null)))
                .hasSize(5);
    }

    private WorkExperienceItemRequestDTO experience(EmploymentStatus status, LocalDate end) {
        return new WorkExperienceItemRequestDTO("회사", "사원", EmploymentType.FULL_TIME, status,
                LocalDate.of(2020, 1, 1), end, "업무", null);
    }

    @Test
    @DisplayName("경력: 재직중이면 퇴사일이 없어야 하고, 퇴사면 입사일 이후(같은 날 포함) 퇴사일이 필수다")
    void experience_EndDateRules() {
        assertThat(validator.validate(experience(EmploymentStatus.EMPLOYED, null))).isEmpty();
        assertThat(validator.validate(experience(EmploymentStatus.EMPLOYED, LocalDate.of(2021, 1, 1)))).isNotEmpty();
        assertThat(validator.validate(experience(EmploymentStatus.RESIGNED, null))).isNotEmpty();
        assertThat(validator.validate(experience(EmploymentStatus.RESIGNED, LocalDate.of(2020, 1, 1)))).isEmpty();
        assertThat(validator.validate(experience(EmploymentStatus.RESIGNED, LocalDate.of(2019, 12, 31)))).isNotEmpty();
    }

    @Test
    @DisplayName("경력: 회사·직급·형태·재직 상태·입사일·업무는 필수다")
    void experience_Required() {
        assertThat(validator.validate(new WorkExperienceItemRequestDTO(null, null, null, null, null, null, " ", null)))
                .hasSize(6);
    }

    @Test
    @DisplayName("자격증: 이름·취득일은 필수, 점수는 50자 이하, 발급처·점수는 선택이다")
    void certificate_Rules() {
        assertThat(validator.validate(new CertificateItemRequestDTO("토익", LocalDate.now(), null, null))).isEmpty();
        assertThat(validator.validate(new CertificateItemRequestDTO(" ", null, null, null))).hasSize(2);
        assertThat(validator.validate(new CertificateItemRequestDTO("토익", LocalDate.now(), null, "x".repeat(51))))
                .hasSize(1);
    }

    @Test
    @DisplayName("수상: 이름·기관·날짜·설명 모두 필수다")
    void award_Required() {
        assertThat(validator.validate(new AwardItemRequestDTO("상", "기관", LocalDate.now(), "설명"))).isEmpty();
        assertThat(validator.validate(new AwardItemRequestDTO(" ", null, null, " "))).hasSize(4);
    }
}
