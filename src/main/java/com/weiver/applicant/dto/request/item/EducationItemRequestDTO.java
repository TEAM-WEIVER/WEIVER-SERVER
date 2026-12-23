package com.weiver.applicant.dto.request.item;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.Status;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Set;

@Schema(description = "이력서 학력 한 칸 저장 요청 DTO (추가·수정 공용, 항목 전체 값)")
public record EducationItemRequestDTO(

        @Schema(description = "학위", example = "BACHELOR",
                allowableValues = {"HIGH_SCHOOL", "ASSOCIATE", "BACHELOR", "MASTER", "DOCTOR"})
        @NotNull(message = "학력 유형은 필수 입력값입니다.")
        Degree degreeType,

        @Schema(description = "학교 이름", example = "한양대학교")
        @NotBlank(message = "학교 이름은 필수 입력값입니다.")
        String schoolName,

        @Schema(description = "전공", example = "컴퓨터학부")
        @NotBlank(message = "전공은 필수 입력값입니다.")
        String major,

        @Schema(description = "학점 (선택, 입력하면 만점 필수)", example = "4.10", nullable = true)
        @Digits(integer = 1, fraction = 2, message = "학점은 소수 둘째 자리까지 입력할 수 있습니다.")
        BigDecimal gpa,

        @Schema(description = "학점 만점 (4.3 또는 4.5, 학점이 있을 때만)", example = "4.5", nullable = true)
        BigDecimal gpaScale,

        @Schema(description = "입학 년월", example = "2021-03", type = "string")
        @NotNull(message = "입학 날짜는 필수 입력값입니다.")
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM", timezone = "Asia/Seoul")
        YearMonth startDate,

        @Schema(description = "졸업 년월 (선택)", example = "2027-02", type = "string", nullable = true)
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM", timezone = "Asia/Seoul")
        YearMonth endDate,

        @Schema(description = "학적 상태", example = "ACTIVE",
                allowableValues = {"GRADUATED", "LEAVE_OF_ABSENCE", "GRADUATION_POSTPONED", "ACTIVE", "GRADUATION_EXPECTED"})
        @NotNull(message = "졸업 상태는 필수 입력값입니다.")
        Status status) {

    private static final Set<BigDecimal> ALLOWED_SCALES = Set.of(new BigDecimal("4.3"), new BigDecimal("4.5"));

    @JsonIgnore
    @AssertTrue(message = "학점과 학점 만점은 함께 입력하거나 함께 비워야 합니다.")
    public boolean isGpaPairValid() {
        return (gpa == null) == (gpaScale == null);
    }

    @JsonIgnore
    @AssertTrue(message = "학점 만점은 4.3 또는 4.5만 입력할 수 있습니다.")
    public boolean isGpaScaleAllowed() {
        return gpaScale == null || ALLOWED_SCALES.stream().anyMatch(allowed -> allowed.compareTo(gpaScale) == 0);
    }

    @JsonIgnore
    @AssertTrue(message = "학점은 0 이상 학점 만점 이하여야 합니다.")
    public boolean isGpaInRange() {
        if (gpa == null || gpaScale == null) {
            return true;
        }
        return gpa.signum() >= 0 && gpa.compareTo(gpaScale) <= 0;
    }
}
