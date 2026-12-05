package com.weiver.portfolio.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ApplicationPortfolioTitleRequestDTO(
        @NotBlank(message = "포트폴리오 제목은 필수입니다.")
        @Size(max = 255, message = "포트폴리오 제목은 255자 이하여야 합니다.")
        String title
) {
}
