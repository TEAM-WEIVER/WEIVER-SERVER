package com.weiver.jobposting.type;

/** 면접을 시작할 수 없을 때 사용자에게 보여 줄 안내. 면접을 시작할 수 있으면 안내가 없다(null). */
public enum PostingAnalysisGuidanceType {
    /** 분석을 시작하지 않았다. */
    ANALYSIS_NOT_STARTED,
    /** JD 또는 서류 분석이 진행 중이다. */
    ANALYSIS_IN_PROGRESS,
    /** JD 분석이 실패했다. */
    JD_ANALYSIS_FAILED,
    /** 공고 내용이 부족해 서버가 JD 성공 회신을 거절했다. 공고를 보완한 뒤 다시 분석해야 한다. */
    JD_CONTENT_INSUFFICIENT,
    /** 서류 분석이 실패했다. AI의 실패 원인은 해석하지 않는다. */
    DOCUMENT_ANALYSIS_FAILED,
    /** 등록한 포트폴리오 PDF를 분석에 쓰지 못해 서버가 성공 회신을 거절했다. */
    PORTFOLIO_NOT_ANALYZED,
    /** 직군·직무를 확정하지 못했다. */
    JOB_ROLE_UNRESOLVED
}
