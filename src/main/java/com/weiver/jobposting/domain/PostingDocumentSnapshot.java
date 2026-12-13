package com.weiver.jobposting.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDate;
import java.util.List;

/**
 * 공고별 지원 서류 제출본. 제출 시점의 공고별 이력서 항목, 최종 자기소개서, PDF 위치만 담는다.
 *
 * <p>공고·서류 버전, 요청 ID, 시각, 서명 URL은 담지 않는다. 그래서 같은 서류면 같은 해시가 나온다.
 * 분석 요청 data의 서류 필드와 같은 snake_case 형식으로 jsonb에 저장한다.
 */
public record PostingDocumentSnapshot(
        List<EducationData> educations,
        List<ExperienceData> experiences,
        List<String> certifications,
        List<AwardData> awards,
        List<EssayData> essay,
        /** PDF를 등록하지 않았으면 null이다. */
        @JsonInclude(JsonInclude.Include.ALWAYS)
        PortfolioData portfolio
) {
    public PostingDocumentSnapshot {
        educations = List.copyOf(educations);
        experiences = List.copyOf(experiences);
        certifications = List.copyOf(certifications);
        awards = List.copyOf(awards);
        essay = List.copyOf(essay);
    }

    /** 제출본이 참조하는 S3 객체 키. PDF가 없으면 null이다. */
    public String portfolioObjectKey() {
        return portfolio == null ? null : portfolio.file().key();
    }

    public record EducationData(
            @JsonProperty("education_level") String educationLevel,
            @JsonProperty("school_name") String schoolName,
            String major,
            @JsonProperty("graduation_status") String graduationStatus
    ) {
    }

    public record ExperienceData(
            @JsonProperty("experience_name") String experienceName,
            @JsonProperty("position_title") String positionTitle,
            @JsonProperty("employment_type") String employmentType,
            @JsonProperty("start_date") LocalDate startDate,
            /** 재직 중이면 null. */
            @JsonProperty("end_date") LocalDate endDate,
            /** 담당 업무를 적지 않았으면 null. */
            String responsibilities
    ) {
    }

    public record AwardData(
            @JsonProperty("award_name") String awardName,
            /** 발행 기관을 적지 않았으면 null. */
            String issuer,
            @JsonProperty("award_date") LocalDate awardDate
    ) {
    }

    public record EssayData(String question, String answer) {
    }

    public record PortfolioData(
            @JsonProperty("portfolio_public_id") String portfolioPublicId,
            PortfolioFileData file
    ) {
    }

    /**
     * AI 서버가 S3에서 직접 내려받을 PDF 위치. {@code key}는 디코딩된 객체 키다.
     * S3 버전 관리를 쓰지 않으므로 {@code version_id}는 항상 JSON null이다.
     */
    public record PortfolioFileData(
            String bucket,
            String key,
            @JsonProperty("file_name") String fileName,
            @JsonProperty("file_size") long fileSize,
            @JsonProperty("version_id") @JsonInclude(JsonInclude.Include.ALWAYS) String versionId
    ) {
        public static PortfolioFileData of(String bucket, String key, String fileName, long fileSize) {
            return new PortfolioFileData(bucket, key, fileName, fileSize, null);
        }
    }
}
