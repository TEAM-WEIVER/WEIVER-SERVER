package com.weiver.portfolio.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@Slf4j
final class PortfolioFileValidator {

    private static final String PDF_EXTENSION = "pdf";
    private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    // 전역 multipart 한도(spring.servlet.multipart.max-file-size: 10MB)와 같은 기준이다.
    private static final long MAX_PORTFOLIO_FILE_SIZE = 10L * 1024 * 1024;

    private PortfolioFileValidator() {
    }

    /**
     * 포트폴리오 파일은 PDF만, 10MB까지 받는다. S3 업로드 전에 호출한다.
     * Content-Type은 클라이언트가 바꿀 수 있어 기준으로 쓰지 않고, 확장자와 파일 앞 5바이트(%PDF-)로 판별한다.
     */
    static void validate(MultipartFile file) {
        String extension = StringUtils.getFilenameExtension(file.getOriginalFilename());
        if (!PDF_EXTENSION.equalsIgnoreCase(extension)) {
            throw new BusinessException(ErrorCode.PORTFOLIO_INVALID_FILE_TYPE);
        }
        if (file.getSize() > MAX_PORTFOLIO_FILE_SIZE) {
            throw new BusinessException(ErrorCode.PORTFOLIO_FILE_TOO_LARGE);
        }
        if (!hasPdfSignature(file)) {
            throw new BusinessException(ErrorCode.PORTFOLIO_INVALID_FILE_TYPE);
        }
    }

    private static boolean hasPdfSignature(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            byte[] header = inputStream.readNBytes(PDF_SIGNATURE.length);
            return Arrays.equals(header, PDF_SIGNATURE);
        } catch (IOException e) {
            // 업로드된 파일을 서버가 읽지 못한 것은 클라이언트 입력 문제가 아니다.
            // S3Service.uploadToS3의 IOException 처리와 같이 log.error(Sentry 전송)로 남기고 INTERNAL_SERVER_ERROR로 응답한다.
            log.error("포트폴리오 파일 헤더 읽기 실패. errorType={}", e.getClass().getSimpleName(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "파일을 읽을 수 없습니다.");
        }
    }
}
