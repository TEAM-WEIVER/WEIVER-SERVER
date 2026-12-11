package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.analysis.domain.DetailAnalysisReport;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

@Schema(description = "면접 세션 상세 리포트. 저장된 jsonb를 가공하지 않고 그대로 돌려준다.")
public record InterviewSessionReportResponseDTO(
        @Schema(description = "기술핏 평가(AI evaluation 원문: criteria_summary, evidence 등). overall_score는 항상 null이며, "
                + "총점은 리포트 상세 API(`/report`)의 skill_fit.overall_score를 쓴다")
        @JsonProperty("skill_analysis")
        Map<String, Object> skillAnalysis,

        @Schema(description = "컬처핏 평가(extracted_culturefit, culture_axis, culture_axis_scores)")
        @JsonProperty("culture_analysis")
        Map<String, Object> cultureAnalysis
) {
    public static InterviewSessionReportResponseDTO from(DetailAnalysisReport report) {
        return new InterviewSessionReportResponseDTO(report.getSkillAnalysis(), report.getCultureAnalysis());
    }
}
