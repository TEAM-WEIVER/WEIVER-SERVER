package com.weiver.applicant.dto.request;

import com.weiver.applicant.type.ResumeSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "공고별 이력서 생성 요청 DTO")
public record ResumeCreateRequestDTO(

        @Schema(description = "시작점 (EMPTY: 빈 이력서, MASTER: 마스터 이력서 항목 복사)", example = "MASTER",
                allowableValues = {"EMPTY", "MASTER"})
        @NotNull(message = "이력서 시작점(source)은 필수 입력값입니다.")
        ResumeSource source) {
}
