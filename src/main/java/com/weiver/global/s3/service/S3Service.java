package com.weiver.global.s3.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.dto.S3ObjectLocation;
import io.awspring.cloud.s3.ObjectMetadata;
import io.awspring.cloud.s3.S3Template;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class S3Service {

    private final S3Template s3Template;

    @Value("${spring.cloud.aws.s3.bucket.public}")
    private final String publicBucket;

    @Value("${spring.cloud.aws.s3.bucket.private}")
    private final String privateBucket;

    private static final List<String> ALLOWED_EXTENSIONS = Arrays.asList(

            "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "tif", "tiff",

            "pdf", "txt", "csv", "rtf",

            "doc", "docx", "xls", "xlsx", "ppt", "pptx",

            "hwp", "hwpx",

            "wav"
    );

    public String publicUpload(MultipartFile file, String dirName) {
        return uploadToS3(file, dirName, publicBucket, null);
    }

    public String privateUpload(MultipartFile file, String dirName) {
        return uploadToS3(file, dirName, privateBucket, null);
    }

    public String privateUpload(MultipartFile file, String dirName, String contentType) {
        return uploadToS3(file, dirName, privateBucket, contentType);
    }

    /**
     * 서버가 만든 바이트(예: TTS 질문 음성)를 private 버킷의 지정한 키에 저장하고 객체 URL을 돌려준다.
     * Presigned URL은 반환된 URL로 {@link #getPresignedUrl(String)}을 호출해 만든다.
     * 실패는 모두 BusinessException으로 변환한다(호출자가 폴백할 수 있도록).
     */
    public String privateUploadBytes(byte[] content, String objectKey, String contentType) {
        if (content == null || content.length == 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "업로드할 파일이 없습니다.");
        }
        if (!StringUtils.hasText(contentType)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "잘못된 파일 형식입니다.");
        }
        validateObjectKey(objectKey);
        validateFileExtension(objectKey);

        ObjectMetadata metadata = ObjectMetadata.builder()
                .contentType(contentType)
                .build();

        try (InputStream inputStream = new ByteArrayInputStream(content)) {
            return s3Template.upload(privateBucket, objectKey, inputStream, metadata).getURL().toString();
        } catch (IOException | RuntimeException e) {
            log.error("S3 바이트 업로드 실패. key={}, errorType={}", objectKey, e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "파일 업로드에 실패했습니다.");
        }
    }

    public String getPresignedUrl(String fileUrl) {
        if (!StringUtils.hasText(fileUrl)) {
            return null;
        }

        try {
            String targetBucket = fileUrl.contains(privateBucket) ? privateBucket : publicBucket;
            String objectKey = extractObjectKey(fileUrl);

            URL presignedUrl = s3Template.createSignedGetURL(targetBucket, objectKey, Duration.ofMinutes(30));

            return presignedUrl.toString();

        } catch (Exception e) {
            log.error("Presigned URL 생성 실패 (URL: {}): {}", fileUrl, e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "다운로드 URL 생성에 실패했습니다.");
        }
    }

    public void deleteFile(String fileUrl) {
        if (!StringUtils.hasText(fileUrl)) {
            return;
        }

        try {
            String targetBucket = fileUrl.contains(privateBucket) ? privateBucket : publicBucket;
            String decodedKey = extractObjectKey(fileUrl);

            s3Template.deleteObject(targetBucket, decodedKey);

        } catch (Exception e) {
            log.error("S3 파일 삭제 실패 (URL: {}): {}", fileUrl, e.getMessage(), e);
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
    }

    /**
     * DB 반영 뒤의 정리용 삭제다. 실패해도 예외를 던지지 않는다.
     * 이미 커밋된 요청을 실패로 응답하지 않기 위함이며, 실패 원인은 {@link #deleteFile(String)}이
     * ERROR(Sentry)로 기록하므로 여기서는 수동 정리 대상임만 남긴다.
     */
    public void deleteFileQuietly(String fileUrl) {
        try {
            deleteFile(fileUrl);
        } catch (RuntimeException e) {
            // 전체 URL 대신 수동 정리에 필요한 버킷과 객체 키만 남긴다.
            log.warn("S3 파일 정리 실패, 수동 정리 필요: {}", resolveObjectLocation(fileUrl).orElse(null));
        }
    }

    /** {@link #deleteFileQuietly(String)}과 같지만, URL 없이 버킷과 객체 키로 지운다. */
    public void deleteFileQuietly(S3ObjectLocation location) {
        try {
            s3Template.deleteObject(location.bucket(), location.key());
        } catch (RuntimeException e) {
            log.error("S3 파일 정리 실패, 수동 정리 필요: {}", location, e);
        }
    }

    /** 객체 키만 저장된 private 버킷 파일의 위치. */
    public S3ObjectLocation privateObjectLocation(String objectKey) {
        return new S3ObjectLocation(privateBucket, objectKey);
    }

    /**
     * 저장된 S3 객체 URL을 버킷과 디코딩된 객체 키로 분해한다.
     * 버킷 판별과 키 추출은 {@link #getPresignedUrl(String)}·{@link #deleteFile(String)}과 같은 방식이다.
     *
     * <p>비어 있는 URL은 기존 메서드처럼 "값 없음"으로 본다. 해석할 수 없는 URL도 예외 대신 빈 값을 돌려준다.
     * 이벤트 payload 조합처럼 위치를 못 구하면 파일 정보만 빼고 진행해야 하는 호출자가 try/catch 없이 쓰게 하기 위함이다.
     */
    public Optional<S3ObjectLocation> resolveObjectLocation(String fileUrl) {
        if (!StringUtils.hasText(fileUrl)) {
            return Optional.empty();
        }

        try {
            String targetBucket = fileUrl.contains(privateBucket) ? privateBucket : publicBucket;
            String objectKey = extractObjectKey(fileUrl);
            if (!StringUtils.hasText(objectKey)) {
                return Optional.empty();
            }
            return Optional.of(new S3ObjectLocation(targetBucket, objectKey));
        } catch (Exception e) {
            log.warn("S3 객체 URL 해석 실패. errorType={}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private String uploadToS3(MultipartFile file, String dirName, String targetBucket, String contentType) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "업로드할 파일이 없습니다.");
        }

        String originalFilename = file.getOriginalFilename();

        validateFileExtension(originalFilename);

        String extension = StringUtils.getFilenameExtension(originalFilename);
        String uniqueFileName = dirName + "/" + UUID.randomUUID() + "." + extension;

        ObjectMetadata metadata = ObjectMetadata.builder()
                .contentType(contentType != null ? contentType : file.getContentType())
                .build();

        try (InputStream inputStream = file.getInputStream()) {
            URL url = s3Template.upload(targetBucket, uniqueFileName, inputStream, metadata).getURL();
            return url.toString();
        } catch (IOException e) {
            log.error("S3 업로드 실패: {}", e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "파일 업로드에 실패했습니다.");
        }
    }

    private String extractObjectKey(String fileUrl) throws Exception {
        URL url = URI.create(fileUrl).toURL();
        String objectKey = url.getPath().substring(1);
        return URLDecoder.decode(objectKey, StandardCharsets.UTF_8);
    }

    private void validateObjectKey(String objectKey) {
        if (!StringUtils.hasText(objectKey) || objectKey.startsWith("/") || objectKey.contains("..")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "잘못된 파일 경로입니다.");
        }
    }

    private void validateFileExtension(String originalFilename) {
        if (!StringUtils.hasText(originalFilename)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "잘못된 파일 이름입니다.");
        }

        String extension = StringUtils.getFilenameExtension(originalFilename);

        if (extension == null || !ALLOWED_EXTENSIONS.contains(extension.toLowerCase())) {
            log.warn("허용되지 않은 파일 업로드 시도: {}", originalFilename);
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "지원하지 않는 파일 형식입니다.");
        }
    }
}