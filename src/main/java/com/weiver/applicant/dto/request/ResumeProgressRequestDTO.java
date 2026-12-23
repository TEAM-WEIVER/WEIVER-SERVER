package com.weiver.applicant.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "마스터 이력서 '해당 없음'·작성 완료 저장 요청 DTO (네 값 전체를 보낸다)")
public record ResumeProgressRequestDTO(

        @Schema(description = "경력 '해당 없음'. 경력 항목이 있으면 true로 바꿀 수 없다", example = "false")
        @NotNull(message = "경력 해당 없음 여부는 필수 입력값입니다.")
        Boolean noCareerHistory,

        @Schema(description = "자격증 '해당 없음'. 자격증 항목이 있으면 true로 바꿀 수 없다", example = "false")
        @NotNull(message = "자격증 해당 없음 여부는 필수 입력값입니다.")
        Boolean noCertificateHistory,

        @Schema(description = "수상 '해당 없음'. 수상 항목이 있으면 true로 바꿀 수 없다", example = "true")
        @NotNull(message = "수상 해당 없음 여부는 필수 입력값입니다.")
        Boolean noAwardHistory,

        @Schema(description = "작성 완료. 학력이 1건 이상 있어야 true로 바꿀 수 있다", example = "true")
        @NotNull(message = "작성 완료 여부는 필수 입력값입니다.")
        Boolean completed) {
}
