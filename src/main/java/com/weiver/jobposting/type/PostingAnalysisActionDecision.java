package com.weiver.jobposting.type;

/**
 * 공고별 분석하기 버튼(시작/재시도) 자격 판정 결과(#207·#265 공통 계약).
 */
public enum PostingAnalysisActionDecision {
    /** JD 분석을 처음 시작할 수 있다. */
    START_JD,
    /** JD 분석이 실패 확정돼 JD부터 다시 시도할 수 있다(동일 입력 또는 수정 입력). */
    RETRY_JD,
    /** JD 최초 성공이 있고 서류 분석을 처음 시작할 수 있다(기존 JD 결과 재사용). */
    START_DOCUMENT,
    /** JD 최초 성공이 있고 서류 분석이 실패 확정돼 기존 JD를 재사용해 서류만 다시 시도할 수 있다. */
    RETRY_DOCUMENT,
    /** 현재 단계의 분석이 진행 중이라 중복 요청을 차단한다. */
    BLOCKED_IN_PROGRESS,
    /** 현재 단계의 응답이 지연 기준을 초과했으나 AI 처리 결과 대조 전이므로 중복 요청과 잠금 해제를 차단한다. */
    BLOCKED_RESPONSE_DELAYED,
    /** JD와 서류 분석 모두 최초 성공이 확정돼 재분석을 차단한다. */
    BLOCKED_ALREADY_COMPLETED;

    public boolean isAllowed() {
        return this == START_JD || this == RETRY_JD || this == START_DOCUMENT || this == RETRY_DOCUMENT;
    }

    public boolean isRetry() {
        return this == RETRY_JD || this == RETRY_DOCUMENT;
    }

    public boolean isBlocked() {
        return !isAllowed();
    }
}
