package com.weiver.applicant.dto.response;

import com.weiver.applicant.domain.WorkExperience;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.function.Function;

@Schema(description = "경력 정보 상세 응답 DTO")
public record WorkExperienceDetailResponseDTO(

        @Schema(description = "경력 ID", example = "1")
        Long experienceId,

        @Schema(description = "회사명", example = "에이블리")
        String companyName,

        @Schema(description = "직급", example = "인턴")
        String position,

        @Schema(description = "입사 날짜. 이력서 API는 yyyy-MM, 레거시 온보딩 API는 yyyy-MM-dd", example = "2026-02")
        String startDate,

        @Schema(description = "퇴사 날짜 (현재 재직 중일 경우 null). 형식은 입사 날짜와 같다", example = "2026-08", nullable = true)
        String endDate,

        @Schema(description = "담당 업무 내용", example = "B2B 서비스 백엔드 API 설계 및 개발")
        String duties,

        @Schema(description = "고용 형태 (예: INTERN, FULL_TIME 등)", example = "INTERN")
        String employmentType,

        @Schema(description = "재직 상태 (EMPLOYED, RESIGNED. 이관 전 데이터면 null)", example = "RESIGNED", nullable = true)
        String employmentStatus,

        @Schema(description = "경력 인정 여부", example = "true")
        Boolean isRecognized
) {
    /** 레거시 온보딩 API용. 날짜를 yyyy-MM-dd로 돌려준다. */
    public static WorkExperienceDetailResponseDTO from(WorkExperience workExperience) {
        return of(workExperience, LocalDate::toString);
    }

    /** 이력서 API(마스터·공고별)용. 날짜를 yyyy-MM으로 돌려준다(#276). */
    public static WorkExperienceDetailResponseDTO fromResume(WorkExperience workExperience) {
        return of(workExperience, date -> YearMonth.from(date).toString());
    }

    private static WorkExperienceDetailResponseDTO of(WorkExperience workExperience,
                                                      Function<LocalDate, String> dateFormat) {
        return new WorkExperienceDetailResponseDTO(
                workExperience.getExperienceId(),
                workExperience.getCompanyName(),
                workExperience.getPosition(),
                dateFormat.apply(workExperience.getStartDate()),
                workExperience.getEndDate() != null ? dateFormat.apply(workExperience.getEndDate()) : null,
                workExperience.getDuties(),
                workExperience.getEmploymentType().name(),
                workExperience.getEmploymentStatus() != null ? workExperience.getEmploymentStatus().name() : null,
                workExperience.isRecognized()
        );
    }
}