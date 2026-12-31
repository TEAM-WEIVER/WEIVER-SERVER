package com.weiver.jobposting.type;

import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;

/**
 * 확정된 분석 실패(status=FAILED)의 원인 분류. DB에 별도 컬럼으로 저장하지 않고 error_stage로 판별한다.
 *
 * <p>회신 지연(REQUESTED 상태에서 지연 기준 초과)은 실패 확정이 아니므로 이 분류에 포함하지 않는다.
 */
public enum PostingAnalysisFailureCause {
    /** AI가 명시적으로 FAILED를 회신했다(정상 완료 이벤트 또는 AI 상태 대조 결과). */
    AI_EXPLICIT_FAILURE,
    /** AI가 SUCCEEDED를 회신했으나 서버 수락 조건(공고 내용 부족·PDF 미분석·직군/직무 누락)을 충족하지 못했다. */
    RESULT_REJECTED,
    /** DB 커밋 후 RabbitMQ 발행 단계에서 동기 전송 실패 또는 브로커 NACK으로 미전달이 확정됐다. */
    PUBLISH_FAILED,
    /** 대조·복구 절차를 통해 AI 미수신 또는 유실이 확정됐다. */
    RECONCILIATION_MISSING;

    /** 실패 행의 error_stage로 실패 원인을 분류한다. */
    public static PostingAnalysisFailureCause fromErrorStage(String errorStage) {
        if (PostingAnalysisAttempt.EVENT_PUBLISH_STAGE.equals(errorStage)) {
            return PUBLISH_FAILED;
        }
        if (PostingDocumentAnalysis.RESULT_ACCEPTANCE_STAGE.equals(errorStage)) {
            return RESULT_REJECTED;
        }
        if (PostingAnalysisAttempt.RECOVERY_RECONCILIATION_STAGE.equals(errorStage)) {
            return RECONCILIATION_MISSING;
        }
        return AI_EXPLICIT_FAILURE;
    }
}
