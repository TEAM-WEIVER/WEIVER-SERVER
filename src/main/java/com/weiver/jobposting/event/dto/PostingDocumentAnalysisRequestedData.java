package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;

import java.util.List;
import java.util.Objects;

/**
 * 공고별 지원 서류 분석 요청(POSTING_DOCUMENT_ANALYSIS_REQUESTED) data.
 *
 * <p>공고와 두 버전으로 분석 대상을 지정하고, 서류 필드는 제출본을 그대로 옮긴다. JD 요청에는 {@code jd_version}이
 * 없으므로 AI가 이 값으로 JD 결과를 고르는 방식은 AI 협의 대상이다.
 */
public record PostingDocumentAnalysisRequestedData(
        @JsonProperty("applicant_id") Long applicantId,
        @JsonProperty("posting_public_id") String postingPublicId,
        @JsonProperty("jd_version") int jdVersion,
        @JsonProperty("submission_version") int submissionVersion,
        List<PostingDocumentSnapshot.EducationData> educations,
        List<PostingDocumentSnapshot.ExperienceData> experiences,
        List<String> certifications,
        List<PostingDocumentSnapshot.AwardData> awards,
        List<PostingDocumentSnapshot.EssayData> essay,
        /** PDF가 없는 제출본이면 null이다. */
        @JsonInclude(JsonInclude.Include.ALWAYS)
        PostingDocumentSnapshot.PortfolioData portfolio
) {
    public static PostingDocumentAnalysisRequestedData of(
            Long applicantId, String postingPublicId, int jdVersion, int submissionVersion,
            PostingDocumentSnapshot documents) {
        Objects.requireNonNull(documents, "documents must not be null");
        return new PostingDocumentAnalysisRequestedData(
                Objects.requireNonNull(applicantId, "applicantId must not be null"),
                Objects.requireNonNull(postingPublicId, "postingPublicId must not be null"),
                jdVersion,
                submissionVersion,
                documents.educations(),
                documents.experiences(),
                documents.certifications(),
                documents.awards(),
                documents.essay(),
                documents.portfolio()
        );
    }
}
