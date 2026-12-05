package com.weiver.portfolio.dto.response;

import com.weiver.global.s3.dto.S3ObjectLocation;

public record ApplicationPortfolioFileDTO(
        String portfolioPublicId,
        S3ObjectLocation location,
        String fileName,
        String fileType,
        long fileSize
) {
}
