package com.weiver.analysis.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * 기술핏 평가의 역량 6개. 선언 순서가 화면 표시 순서다(레이더 차트 12시 방향부터 시계 방향, % 카드 순서).
 *
 * <p>{@code key}는 AI payload {@code evaluation.criteria_summary}의 키이고 {@code displayName}은 화면 표기다.
 * jsonb는 키 순서를 보존하지 않으므로 응답 순서는 이 enum으로 고정한다(#246).
 *
 * <p>AI는 이 6개에 {@link #TECHNICAL_ACCURACY_KEY}를 더한 7개 기준을 평가한다. 기술 정확성은 역량 차트에 넣지 않고
 * 따로 보여 준다.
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

    /** AI 평가 기준 중 역량 차트에 넣지 않는 기술 정확성의 키({@code criteria_summary.technical_accuracy}). */
    public static final String TECHNICAL_ACCURACY_KEY = "technical_accuracy";

    /** AI가 평가하는 기준 7개의 키. 역량 6개(선언 순서) 뒤에 기술 정확성이 온다. AI {@code ASSESSMENT_CRITERIA}와 같은 집합이다. */
    public static final List<String> ASSESSMENT_CRITERIA_KEYS = Stream.concat(
            Arrays.stream(values()).map(SkillCompetency::getKey),
            Stream.of(TECHNICAL_ACCURACY_KEY)).toList();

    /** AI 기준별 점수({@code criteria_summary.<키>.score})의 최저점과 만점. 1~5 정수 척도다. */
    public static final int MIN_SCORE = 1;
    public static final int MAX_SCORE = 5;

    private final String key;
    private final String displayName;

    /**
     * 5점 척도 점수(정수 또는 정수들의 평균)를 0~100 척도의 정수로 환산한다. 점수가 1~5라 실제 결과는 20~100이다.
     * 예: 4 → 80, 7개 기준 평균 29/7 → 83.
     */
    public static int toPercentage(double score) {
        return (int) Math.round(score / MAX_SCORE * 100);
    }

    /**
     * AI 기준 점수({@code criteria_summary.<키>.score}) 값을 1~5 정수로 읽는다. 4와 4.0처럼 정수값인 숫자만 인정한다.
     *
     * <p>4.5 같은 소수, 범위 밖, 숫자가 아닌 값, 그리고 {@code null}은 모두 {@code null}을 돌려준다.
     * 프로토콜에서 {@code null}은 "근거 부족"이라는 정상 값이므로, {@code null}을 허용할지는 호출부가 정한다.
     */
    public static Integer toScore(Object score) {
        if (!(score instanceof Number number)) {
            return null;
        }
        double value = number.doubleValue();
        if (value != Math.rint(value) || value < MIN_SCORE || value > MAX_SCORE) {
            return null;
        }
        return (int) Math.rint(value);
    }
}
