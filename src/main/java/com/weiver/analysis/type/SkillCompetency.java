package com.weiver.analysis.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 기술핏 평가의 역량 6개. 선언 순서가 화면 표시 순서다(레이더 차트 12시 방향부터 시계 방향, % 카드 순서).
 *
 * <p>{@code key}는 AI payload {@code evaluation.criteria_summary}의 키이고 {@code displayName}은 화면 표기다.
 * jsonb는 키 순서를 보존하지 않으므로 응답 순서는 이 enum으로 고정한다(#246).
 */
@Getter
@RequiredArgsConstructor
public enum SkillCompetency {

    LEARNING("learning", "성장가능성"),
    CONSISTENCY("consistency", "일관성"),
    PROBLEM_SOLVING("problem_solving", "문제해결력"),
    LOGIC("logic", "논리성"),
    COLLABORATION("collaboration", "협업 및 팀워크"),
    ADAPTABILITY("adaptability", "대처능력");

    /** AI 기술 면접 평가 점수({@code average_score}, {@code overall_score})의 만점. 5점 척도다. */
    public static final double MAX_SCORE = 5.0;

    private final String key;
    private final String displayName;

    /** 5점 척도 점수를 0~100 정수로 환산한다. 범위 확인은 호출하는 쪽이 한다. */
    public static int toPercentage(double score) {
        return (int) Math.round(score / MAX_SCORE * 100);
    }
}
