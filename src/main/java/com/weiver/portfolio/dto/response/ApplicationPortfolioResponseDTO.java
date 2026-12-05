package com.weiver.portfolio.dto.response;

public record ApplicationPortfolioResponseDTO(
        String portfolioPublicId,
        String title,
        String fileName,
        String fileType,
        long fileSize,
        String downloadUrl
) {
}
