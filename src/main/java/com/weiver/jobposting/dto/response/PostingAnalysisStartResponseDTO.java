package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** '분석하기'·'다시 시도' 결과. 202는 요청을 접수했다는 뜻이며 AI 분석 완료가 아니다. */
public record PostingAnalysisStartResponseDTO(
        @Schema(description = "공고 공개 ID", example = "3f2a6c1e-8b7d-4e21-9a55-0c1d2e3f4a5b")
        String postingPublicId,
        @Schema(description = "이번에 요청한 단계. JD 최초 성공이 없으면 JD, 있으면 DOCUMENT", example = "JD")
        PostingAnalysisAttempt.Stage requestedStage,
        @Schema(description = "요청 직후 진행 상태(JD_ANALYZING 또는 DOCUMENT_ANALYZING)", example = "JD_ANALYZING")
        PostingAnalysisProgressStatus analysisStatus
) {
    public static PostingAnalysisStartResponseDTO jd(String postingPublicId) {
        return new PostingAnalysisStartResponseDTO(postingPublicId, PostingAnalysisAttempt.Stage.JD,
                PostingAnalysisProgressStatus.JD_ANALYZING);
    }

    public static PostingAnalysisStartResponseDTO document(String postingPublicId) {
        return new PostingAnalysisStartResponseDTO(postingPublicId, PostingAnalysisAttempt.Stage.DOCUMENT,
                PostingAnalysisProgressStatus.DOCUMENT_ANALYZING);
    }
}
