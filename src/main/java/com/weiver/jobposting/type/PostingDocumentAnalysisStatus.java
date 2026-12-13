package com.weiver.jobposting.type;

/**
 * 공고별 지원 서류 분석(②) 요청 1건의 처리 상태. 값을 추가하면 운영(ddl-auto update)은 CHECK 제약을 고치지 않으므로
 * 수동 DDL이 먼저 필요하다.
 */
public enum PostingDocumentAnalysisStatus {
    /** 요청을 기록하고 커밋 뒤 발행했다. AI 회신을 기다린다. */
    REQUESTED,
    /** AI가 면접용 결과를 저장했다고 회신했다. */
    SUCCEEDED,
    /** AI가 실패를 회신했다. */
    FAILED
}
