package com.weiver.analysis.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DetailAnalysisReportTest {

    @Test
    @DisplayName("총점은 역량 6개와 기술 정확성 중 점수가 있는 기준의 평균(1~5)을 0~100으로 환산한다")
    void getOverallScorePercentage_AveragesScoredCriteria() {
        // given: 7개 기준 점수 5, 4, 4, 5, 3, 4, 4 → 평균 29/7 = 4.142… → 83
        DetailAnalysisReport report = report(Map.of(
                "learning", criterion(5), "consistency", criterion(4), "problem_solving", criterion(4),
                "logic", criterion(5), "collaboration", criterion(3), "adaptability", criterion(4),
                "technical_accuracy", criterion(4)));

        // when & then
        assertThat(report.getOverallScorePercentage()).isEqualTo(83);
    }

    @Test
    @DisplayName("점수가 없는 기준(근거 부족)은 총점 평균에서 빠진다")
    void getOverallScorePercentage_SkipsUnscoredCriteria() {
        // given: 점수가 있는 기준은 4와 2뿐이다 → 평균 3 → 60
        Map<String, Object> unscored = new HashMap<>();
        unscored.put("score", null);
        unscored.put("assessment_status", "not_observed");
        DetailAnalysisReport report = report(Map.of(
                "learning", criterion(4), "technical_accuracy", criterion(2), "logic", unscored));

        // when & then
        assertThat(report.getOverallScorePercentage()).isEqualTo(60);
        assertThat(report.getCriterionScore("logic")).isNull();
    }

    @Test
    @DisplayName("점수가 있는 기준이 없거나 평가가 비어 있으면 총점은 null이다")
    void getOverallScorePercentage_ReturnsNullWithoutScores() {
        // given & when & then
        assertThat(DetailAnalysisReport.builder().skillAnalysis(null).build().getOverallScorePercentage()).isNull();
        assertThat(DetailAnalysisReport.builder().skillAnalysis(Map.of()).build().getOverallScorePercentage()).isNull();
        assertThat(report(Map.of()).getOverallScorePercentage()).isNull();
    }

    @Test
    @DisplayName("기준 점수는 1~5 정수만 읽는다: 범위 밖이거나 소수이거나 숫자가 아니면 null이다")
    void getCriterionScore_ReadsOnlyOneToFive() {
        // given: 4.0처럼 정수값인 실수는 읽고, 4.5 같은 소수는 버린다
        DetailAnalysisReport report = report(Map.of(
                "learning", criterion(1), "logic", criterion(5),
                "consistency", criterion(0), "collaboration", criterion(6),
                "adaptability", Map.of("score", "4"),
                "problem_solving", Map.of("score", 4.5),
                "technical_accuracy", Map.of("score", 4.0)));

        // when & then
        assertThat(report.getCriterionScore("learning")).isEqualTo(1);
        assertThat(report.getCriterionScore("logic")).isEqualTo(5);
        assertThat(report.getCriterionScore("consistency")).isNull();
        assertThat(report.getCriterionScore("collaboration")).isNull();
        assertThat(report.getCriterionScore("adaptability")).isNull();
        assertThat(report.getCriterionScore("problem_solving")).isNull();
        assertThat(report.getCriterionScore("technical_accuracy")).isEqualTo(4);
        assertThat(report.getCriterionScore("없는_기준")).isNull();
    }

    @Test
    @DisplayName("구형 평가 형식(average_score, 숫자 overall_score)은 읽지 않는다")
    void ignoresLegacyEvaluationFormat() {
        // given: AI 새 평가 형식 이전의 저장값
        DetailAnalysisReport legacy = DetailAnalysisReport.builder().skillAnalysis(Map.of(
                "overall_score", 0.82,
                "criteria_summary", Map.of("logic", Map.of("average_score", 4.5))))
                .build();

        // when & then
        assertThat(legacy.getOverallScorePercentage()).isNull();
        assertThat(legacy.getCriterionScore("logic")).isNull();
        assertThat(legacy.getEvidenceQuestionCodes("logic")).isEmpty();
    }

    @Test
    @DisplayName("평가 이유는 문자열만 읽고, 비어 있으면 null이다")
    void getCriterionRationale_ReadsText() {
        // given
        DetailAnalysisReport report = report(Map.of(
                "technical_accuracy", Map.of("score", 4, "rationale", "개념을 정확히 설명했다."),
                "logic", Map.of("score", 4, "rationale", " ")));

        // when & then
        assertThat(report.getCriterionRationale("technical_accuracy")).isEqualTo("개념을 정확히 설명했다.");
        assertThat(report.getCriterionRationale("logic")).isNull();
        assertThat(report.getCriterionRationale("learning")).isNull();
    }

    @Test
    @DisplayName("근거 질문 코드는 evidence_ids가 가리키는 evidence의 question_code를 evidence 순서로, 중복 없이 모은다")
    void getEvidenceQuestionCodes_FollowsEvidenceIds() {
        // given: ev_0003은 질문 코드가 없고(계획에 없던 질문), ev_0004는 다른 기준의 근거,
        //        ev_0099는 evidence에 없는 ID다
        Map<String, Object> noCode = evidence("ev_0003", null);
        DetailAnalysisReport report = DetailAnalysisReport.builder().skillAnalysis(Map.of(
                "criteria_summary", Map.of(
                        "learning", Map.of("score", 4,
                                "evidence_ids", List.of("ev_0005", "ev_0001", "ev_0003", "ev_0002", "ev_0099")),
                        "logic", Map.of("score", 3, "evidence_ids", List.of("ev_0004")),
                        "collaboration", Map.of("score", 3)),
                "evidence", List.of(
                        evidence("ev_0001", "S_01_00"),
                        evidence("ev_0002", "S_01_00"),
                        noCode,
                        evidence("ev_0004", "S_02_00"),
                        evidence("ev_0005", "S_03_00"))))
                .build();

        // when & then
        assertThat(report.getEvidenceQuestionCodes("learning")).containsExactly("S_01_00", "S_03_00");
        assertThat(report.getEvidenceQuestionCodes("logic")).containsExactly("S_02_00");
        assertThat(report.getEvidenceQuestionCodes("collaboration")).isEmpty();
        assertThat(report.getEvidenceQuestionCodes("adaptability")).isEmpty();
    }

    @Test
    @DisplayName("evidence 목록 자체가 없으면 근거 질문 코드는 빈 목록이다")
    void getEvidenceQuestionCodes_EmptyWithoutEvidenceList() {
        // given
        DetailAnalysisReport report = report(Map.of(
                "learning", Map.of("score", 4, "evidence_ids", List.of("ev_0001"))));

        // when & then
        assertThat(report.getEvidenceQuestionCodes("learning")).isEmpty();
    }

    private DetailAnalysisReport report(Map<String, Object> criteriaSummary) {
        return DetailAnalysisReport.builder().skillAnalysis(Map.of("criteria_summary", criteriaSummary)).build();
    }

    private Map<String, Object> criterion(int score) {
        return Map.of("score", score, "assessment_status", "scored");
    }

    /** AI EvidenceRecord 발췌. question_code는 null일 수 있다. */
    private Map<String, Object> evidence(String id, String questionCode) {
        Map<String, Object> record = new HashMap<>();
        record.put("id", id);
        record.put("question_code", questionCode);
        record.put("status", "active");
        record.put("origin", "turn_observation");
        return record;
    }
}
