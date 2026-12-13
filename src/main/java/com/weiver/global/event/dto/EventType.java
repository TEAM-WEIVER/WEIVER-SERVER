package com.weiver.global.event.dto;

public enum EventType {
    // 구직자 프로필 동기화(과거 이벤트 수신 무시용으로만 남긴다. 발행하지 않는다)
    APPLICANT_PROFILE_SYNC_COMPLETED,

    // 구직자 지원 공고 JD 분석
    POSTING_JD_ANALYSIS_REQUESTED,
    POSTING_JD_ANALYSIS_COMPLETED,

    // 구직자 공고별 지원 서류 분석(완료 수신은 #260)
    POSTING_DOCUMENT_ANALYSIS_REQUESTED,

    // 기존 기업 JD 분석
    JD_ANALYSIS_REQUESTED,
    JD_ANALYSIS_COMPLETED,

    // 구직자 분석
    APPLICANT_ANALYSIS_REQUESTED,
    APPLICANT_ANALYSIS_COMPLETED,

    // 기업 - 구직자 매칭
    MATCHING_REQUESTED,
    MATCHING_COMPLETED,

    // 면접 질문 생성(답변 제출 및 다음 질문 생성)
    INTERVIEW_QUESTION_REQUESTED,
    INTERVIEW_QUESTION_GENERATED,

    // 면접 스크립트 저장
    INTERVIEW_TRANSCRIPT_SAVE_REQUESTED,
    INTERVIEW_TRANSCRIPT_SAVED,

    // 인터뷰 내용으로 리포트 생성
    INTERVIEW_REPORT_REQUESTED,
    INTERVIEW_REPORT_COMPLETED
}
