package com.weiver.applicant.dto.request.item;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

@Schema(description = "이력서 수상 한 칸 저장 요청 DTO (추가·수정 공용, 항목 전체 값)")
public record AwardItemRequestDTO(

        @Schema(description = "수상 이름", example = "최우수상")
        @NotBlank(message = "수상 이름은 필수 입력값입니다.")
        String awardName,

        @Schema(description = "수여 기관", example = "한국인터넷진흥원")
        @NotBlank(message = "발급 기관은 필수 입력값입니다.")
        String issuer,

        @Schema(description = "수상 날짜", example = "2024-05-01", type = "string")
        @NotNull(message = "수상 날짜는 필수 입력값입니다.")
        LocalDate awardDate,

        @Schema(description = "수상 설명", example = "교내 해커톤 1위")
        @NotBlank(message = "수상 설명은 필수 입력값입니다.")
        String description) {
}
