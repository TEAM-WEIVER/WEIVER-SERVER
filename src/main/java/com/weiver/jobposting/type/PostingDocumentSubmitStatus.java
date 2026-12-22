package com.weiver.jobposting.type;

/** 제출 응답의 분석 처리 상태. 분석 결과(성공·실패)는 #260의 상태 조회에서 다룬다. */
public enum PostingDocumentSubmitStatus {
    /** 제출본만 기록했다. 분석은 '분석하기'(#265)에서 요청한다. */
    NOT_REQUESTED
}
