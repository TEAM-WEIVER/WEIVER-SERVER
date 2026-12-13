package com.weiver.jobposting.type;

/** 제출 응답의 분석 처리 상태. 분석 결과(성공·실패)는 #260의 상태 조회에서 다룬다. */
public enum PostingDocumentSubmitStatus {
    /** 제출본만 기록했다. 현재 JD 분석이 성공하면 서류 분석을 요청한다. */
    WAITING_JD,
    /** 현재 JD 버전과 이 제출본 조합의 서류 분석을 요청했다. */
    REQUESTED
}
