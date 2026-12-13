package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.type.PostingDocumentSubmitStatus;

/**
 * 서류 최종 제출 결과. {@code changed}가 false면 직전 제출본과 서류가 같아 새 버전과 분석 요청을 만들지 않았다.
 */
public record PostingDocumentSubmitResponseDTO(
        String postingPublicId,
        int submissionVersion,
        boolean changed,
        PostingDocumentSubmitStatus analysisStatus
) {
}
