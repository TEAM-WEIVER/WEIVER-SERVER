package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.service.InterviewReadiness;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 공고별 분석 진행 상태와 면접 가능 여부. 분석 상세 결과(job·role·error·portfolio 원문)와 버전·내부 ID는 내보내지 않는다.
 */
public record PostingDocumentAnalysisResponseDTO(
        @Schema(description = "공고 공개 ID") String postingPublicId,
        @Schema(description = "분석 진행 상태. JD와 서류는 공고마다 최초 성공 1회만 인정한다")
        PostingAnalysisProgressStatus analysisStatus,
        @Schema(description = "인정된 성공이 없고 가장 최근 분석이 실패해 다시 시도할 수 있는지") boolean retryable,
        @Schema(description = "지금 면접을 시작할 수 있는지") boolean interviewAvailable,
        @Schema(description = "면접을 시작할 수 없을 때의 안내. 시작할 수 있으면 null. "
                + "JD_CONTENT_INSUFFICIENT면 공고 내용을 보완한 뒤 다시 분석해야 한다", nullable = true)
        PostingAnalysisGuidanceType guidance
) {
    public static PostingDocumentAnalysisResponseDTO from(InterviewReadiness readiness) {
        return new PostingDocumentAnalysisResponseDTO(readiness.postingPublicId(), readiness.analysisStatus(),
                readiness.retryable(), readiness.available(), readiness.guidance());
    }
}
