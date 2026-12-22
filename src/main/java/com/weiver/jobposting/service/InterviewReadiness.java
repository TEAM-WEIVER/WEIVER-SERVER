package com.weiver.jobposting.service;

import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;

/**
 * 공고별 면접 준비 판정 결과. 조회 API와 면접 시작·후속 질문(#261)이 같은 판정을 쓴다.
 *
 * <p>documentAnalysisId·job·role은 면접 진행(시작·후속 질문)용이며 조회 응답에는 내보내지 않는다. 세 값은 인정된 최초 서류 분석
 * 성공 행에서만 채우며, 그 밖에는 모두 null이다. 실패 행(서버가 거절한 성공 회신 포함)의 job·role은 넣지 않는다.
 * available이 true이면 세 값은 모두 null이 아니다.
 *
 * @param guidance           면접을 시작할 수 없을 때의 안내. available이면 null
 * @param retryable          인정된 성공이 없고 가장 최근 단계 요청이 실패했는지
 * @param documentAnalysisId 인정된 최초 서류 분석 성공 행 PK
 */
public record InterviewReadiness(
        String postingPublicId,
        boolean available,
        PostingAnalysisGuidanceType guidance,
        PostingAnalysisProgressStatus analysisStatus,
        boolean retryable,
        Long documentAnalysisId,
        String job,
        String role
) {
}
