package com.weiver.interview.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

@Getter
@RequiredArgsConstructor
public enum InterviewSessionStatus {

    STARTED("시작"), // session row 생성
    WAITING_FOR_QUESTION("질문 생성 대기"), // AI 질문 생성 요청 발행 완료
    QUESTION_READY("질문 수신"), // AI 질문 생성 결과 수신
    FINISHED("종료"), // 면접 종료
    TRANSCRIPT_SAVE_REQUESTED("스크립트 저장 요청"), // 면접 스크립트 저장 요청 발행
    TRANSCRIPT_SAVED("스크립트 저장 완료"), // AI 서버에 면접 스크립트 저장 완료
    REPORT_REQUESTED("리포트 생성 요청"), // 최종 평가(보고서) 요청 발행
    REPORT_COMPLETED("리포트 생성 완료"), // 최종 평가(보고서) 저장 완료
    FAILED("실패"); // AI 처리를 끝내지 못함. 제출한 적이 있으면 다시 제출할 수 있다

    /** AI 회신을 기다리는 상태. 답변을 기다리거나(QUESTION_READY) 제출 전인(FINISHED) 세션은 들어가지 않는다. */
    public static final Set<InterviewSessionStatus> AWAITING_AI = Collections.unmodifiableSet(
            EnumSet.of(WAITING_FOR_QUESTION, TRANSCRIPT_SAVE_REQUESTED, REPORT_REQUESTED));

    private final String status;
}
