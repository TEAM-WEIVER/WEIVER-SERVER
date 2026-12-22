package com.weiver.jobposting.type;

/**
 * 진행 중(REQUESTED) 분석 시도의 응답 지연 상태.
 *
 * <p>DELAYED는 완료 이벤트 유실 또는 장기 대기 가능성을 뜻하며, 실패 확정·잠금 해제·자동 재발행의 근거가 아니다.
 */
public enum PostingAnalysisDelayStatus {
    /** 현재 진행 중인 시도가 없다. */
    NOT_IN_PROGRESS,
    /** 진행 중이며 단계별 지연 기준 이내이거나 지연 기준이 아직 설정되지 않았다. */
    WITHIN_THRESHOLD,
    /** 진행 중이며 단계별 지연 기준(deadlineAt 또는 requestedAt + 기준 시간)을 초과해 원 요청 대조가 필요하다. */
    DELAYED
}
