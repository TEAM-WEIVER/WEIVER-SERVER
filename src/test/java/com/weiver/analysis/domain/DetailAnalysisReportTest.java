package com.weiver.analysis.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DetailAnalysisReportTest {

    @Test
    @DisplayName("overall_score(5점 척도)를 0~100 정수로 반올림해 환산한다")
    void getOverallScorePercentage_ConvertsFivePointScale() {
        // given & when & then
        assertThat(report(4.15).getOverallScorePercentage()).isEqualTo(83);
        assertThat(report(4).getOverallScorePercentage()).isEqualTo(80);
        assertThat(report(0).getOverallScorePercentage()).isEqualTo(0);
        assertThat(report(5.0).getOverallScorePercentage()).isEqualTo(100);
    }

    @Test
    @DisplayName("환산 결과가 0~100을 벗어나면 null이다: 다른 척도로 온 값을 화면에 내보내지 않는다")
    void getOverallScorePercentage_ReturnsNullWhenOutOfRange() {
        // given: 0~100 척도로 온 81, 범위를 넘는 5.5, 음수
        // when & then
        assertThat(report(81).getOverallScorePercentage()).isNull();
        assertThat(report(5.5).getOverallScorePercentage()).isNull();
        assertThat(report(-0.1).getOverallScorePercentage()).isNull();
    }

    @Test
    @DisplayName("값이 없거나 숫자가 아니면 null이다")
    void getOverallScorePercentage_ReturnsNullWhenMissingOrNotNumber() {
        // given & when & then
        assertThat(DetailAnalysisReport.builder().skillAnalysis(null).build().getOverallScorePercentage()).isNull();
        assertThat(DetailAnalysisReport.builder().skillAnalysis(Map.of()).build().getOverallScorePercentage()).isNull();
        assertThat(DetailAnalysisReport.builder().skillAnalysis(Map.of("overall_score", "4.0")).build()
                .getOverallScorePercentage()).isNull();
    }

    private DetailAnalysisReport report(Number overallScore) {
        return DetailAnalysisReport.builder().skillAnalysis(Map.of("overall_score", overallScore)).build();
    }
}
