package com.weiver.applicant.dto.request.item;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

@Schema(description = "이력서 자격증 한 칸 저장 요청 DTO (추가·수정 공용, 항목 전체 값)")
public record CertificateItemRequestDTO(

        @Schema(description = "자격증 이름", example = "TOEIC")
        @NotBlank(message = "자격증 이름은 필수 입력값입니다.")
        String certificateName,

        @Schema(description = "취득 날짜", example = "2024-01-01", type = "string")
        @NotNull(message = "취득 날짜는 필수 입력값입니다.")
        LocalDate acquisitionDate,

        @Schema(description = "발급 기관 (선택)", example = "ETS", nullable = true)
        String issuer,

        @Schema(description = "점수 또는 등급 (선택, 50자 이하)", example = "900", nullable = true)
        @Size(max = 50, message = "점수 또는 등급은 50자 이하로 입력해야 합니다.")
        String scoreOrGrade) {
}
