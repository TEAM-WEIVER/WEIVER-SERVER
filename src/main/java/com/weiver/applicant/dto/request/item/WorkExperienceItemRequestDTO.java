package com.weiver.applicant.dto.request.item;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.YearMonth;

@Schema(description = "이력서 경력 한 칸 저장 요청 DTO (추가·수정 공용, 항목 전체 값)")
public record WorkExperienceItemRequestDTO(

        @Schema(description = "회사명", example = "쿠팡플레이")
        @NotBlank(message = "회사명은 필수입니다.")
        String companyName,

        @Schema(description = "직급", example = "대리")
        @NotBlank(message = "직급은 필수 입력값입니다.")
        String position,

        @Schema(description = "고용 형태 (아르바이트는 PART_TIME)", example = "FULL_TIME",
                allowableValues = {"FULL_TIME", "INTERN", "CONTRACT", "FREELANCER", "MILITARY_SERVICE_EXEMPTION", "PART_TIME"})
        @NotNull(message = "경력 형태는 필수 입력값입니다.")
        EmploymentType employmentType,

        @Schema(description = "재직 상태", example = "RESIGNED", allowableValues = {"EMPLOYED", "RESIGNED"})
        @NotNull(message = "재직 상태는 필수 입력값입니다.")
        EmploymentStatus employmentStatus,

        @Schema(description = "입사 년월 (yyyy-MM). 그달 1일로 저장한다", example = "2019-03", type = "string")
        @NotNull(message = "입사 날짜는 필수 입력값입니다.")
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM", timezone = "Asia/Seoul")
        YearMonth startDate,

        @Schema(description = "퇴사 년월 (yyyy-MM, 재직중이면 비움, 퇴사면 필수)", example = "2024-08", type = "string", nullable = true)
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM", timezone = "Asia/Seoul")
        YearMonth endDate,

        @Schema(description = "담당 업무", example = "백엔드 API 개발")
        @NotBlank(message = "담당 업무는 필수 입력값입니다.")
        String duties,

        @Schema(description = "경력 인정 여부 (생략하면 true)", example = "true", nullable = true)
        Boolean isRecognized) {

    @JsonIgnore
    @AssertTrue(message = "재직중이면 퇴사 날짜를 비우고, 퇴사면 입사 날짜 이후의 퇴사 날짜를 입력해야 합니다.")
    public boolean isEndDateConsistent() {
        if (employmentStatus == null) {
            return true;
        }
        if (employmentStatus == EmploymentStatus.EMPLOYED) {
            return endDate == null;
        }
        if (endDate == null) {
            return false;
        }
        return startDate == null || !endDate.isBefore(startDate);
    }

    /** 인정 여부를 생략하면 true로 본다. */
    public boolean recognizedOrDefault() {
        return isRecognized == null || isRecognized;
    }
}
