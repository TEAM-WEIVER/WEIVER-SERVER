package com.weiver.jobposting.type;

/**
 * 공고별 분석 진행 상태(조회 응답·면접 판정용). DB에 저장하지 않는다.
 *
 * <p>JD와 서류는 공고마다 각각 최초 성공 1회만 인정한다. 성공이 있는 단계는 이후 시도와 관계없이 완료로 본다.
 */
public enum PostingAnalysisProgressStatus {
    /** 진행할 단계의 요청 행이 없다. */
    NOT_STARTED,
    /** JD 성공이 없고 가장 최근 JD 요청이 회신을 기다린다. */
    JD_ANALYZING,
    /** JD 성공이 없고 가장 최근 JD 요청이 실패했다. */
    JD_FAILED,
    /** JD는 완료됐고, 서류 성공이 없으며 가장 최근 서류 요청이 회신을 기다린다. */
    DOCUMENT_ANALYZING,
    /** JD는 완료됐고, 서류 성공이 없으며 가장 최근 서류 요청이 실패했다(서버가 성공 회신을 거절한 경우 포함). */
    DOCUMENT_FAILED,
    /** JD와 서류 모두 인정된 최초 성공이 있다. */
    COMPLETED
}
