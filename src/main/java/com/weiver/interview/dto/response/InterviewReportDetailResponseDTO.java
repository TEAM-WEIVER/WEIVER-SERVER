package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.type.CultureAxis;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.analysis.type.SkillCompetency;
import com.weiver.interview.domain.InterviewSession;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 역량 리포트 상세(가공 응답). 저장된 jsonb({@code skill_analysis}, {@code culture_analysis})를 화면 값으로 바꾼다.
 *
 * <p>이름과 순서는 코드가 정본이다. 역량은 {@link SkillCompetency}, 문화 축과 하위 가치는 {@link CultureAxis}의
 * 선언 순서를 따른다.
 */
@Schema(description = "역량 리포트 상세")
public record InterviewReportDetailResponseDTO(
        @Schema(description = "면접 세션 ID", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("interview_session_id")
        UUID interviewSessionId,

        @Schema(description = "면접을 시작한 지원 공고의 공개 ID. 공고 연결 이전에 만든 세션은 null", nullable = true,
                example = "0f8fad5b-d9cb-469f-a165-70867728950e")
        @JsonProperty("posting_public_id")
        String postingPublicId,

        @Schema(description = "면접 시작 시각(세션 생성 시각)", example = "2026-12-06T10:00:00")
        @JsonProperty("started_at")
        LocalDateTime startedAt,

        @Schema(description = "스킬핏")
        @JsonProperty("skill_fit")
        SkillFit skillFit,

        @Schema(description = "컬처핏")
        @JsonProperty("culture_fit")
        CultureFit cultureFit
) {
    @Schema(description = "스킬핏 요약")
    public record SkillFit(
            @Schema(description = "기술핏 총점. 5점 척도 overall_score를 0~100 정수로 환산한 값. 값이 없거나 환산 결과가 0~100을 벗어나면 null", nullable = true, example = "88")
            @JsonProperty("overall_score")
            Integer overallScore,

            @Schema(description = "역량별 점수. 성장가능성, 일관성, 문제해결력, 논리성, 협업 및 팀워크, 대처능력 순서로 고정이다. "
                    + "점수가 없는 역량은 빠진다")
            @JsonProperty("competencies")
            List<Competency> competencies,

            @Schema(description = "기술스택 키워드. 지원자 단위의 현재 값이며 세션별 값이 아니다", example = "[\"Java\", \"Spring\"]")
            @JsonProperty("skill_tags")
            List<String> skillTags
    ) {
    }

    @Schema(description = "역량 점수")
    public record Competency(
            @Schema(description = "역량 키", example = "learning")
            @JsonProperty("key")
            String key,

            @Schema(description = "역량 이름", example = "성장가능성")
            @JsonProperty("name")
            String name,

            @Schema(description = "5점 척도 평균을 0~100 퍼센트로 환산한 값", example = "92")
            @JsonProperty("percentage")
            int percentage
    ) {
    }

    @Schema(description = "컬처핏 요약")
    public record CultureFit(
            @Schema(description = "이 세션의 컬처핏 좌표로 판정한 스타일. 공격적 혁신가, 포용적 혁신가, 전략적 수호자, 안정적 조력가 중 하나. "
                    + "좌표가 없으면 null", nullable = true, example = "공격적 혁신가")
            @JsonProperty("culturefit_style")
            String culturefitStyle,

            @Schema(description = "4개 문화 축 중 점수가 높은 상위 2개")
            @JsonProperty("top_two_axes")
            List<AxisScore> topTwoAxes,

            @Schema(description = "4개 문화 축과 하위 가치 점수. 자율·혁신, 성과·영향, 안정·질서, 관계·공동체 순서로 고정이다")
            @JsonProperty("axes")
            List<AxisDetail> axes
    ) {
    }

    @Schema(description = "문화 축 점수")
    public record AxisScore(
            @Schema(description = "문화 축 키", example = "openness_to_change")
            @JsonProperty("key")
            String key,

            @Schema(description = "문화 축 이름", example = "자율·혁신")
            @JsonProperty("name")
            String name,

            @Schema(description = "0~100 퍼센트", example = "84")
            @JsonProperty("percentage")
            int percentage
    ) {
    }

    @Schema(description = "문화 축 상세")
    public record AxisDetail(
            @Schema(description = "문화 축 키", example = "openness_to_change")
            @JsonProperty("key")
            String key,

            @Schema(description = "문화 축 이름", example = "자율·혁신")
            @JsonProperty("name")
            String name,

            @Schema(description = "0~100 퍼센트", example = "84")
            @JsonProperty("percentage")
            int percentage,

            @Schema(description = "이 축에 속한 하위 가치 점수. 점수가 없는 하위 가치는 빠진다")
            @JsonProperty("sub_traits")
            List<SubTrait> subTraits
    ) {
    }

    @Schema(description = "하위 가치 점수")
    public record SubTrait(
            @Schema(description = "하위 가치 이름", example = "자기방향")
            @JsonProperty("name")
            String name,

            @Schema(description = "0~100 퍼센트", example = "88")
            @JsonProperty("percentage")
            int percentage
    ) {
    }

    /**
     * @param culturefitStyle 세션 좌표로 판정한 스타일. 좌표가 없으면 null
     * @param skillTags       지원자 단위 기술스택 키워드
     */
    public static InterviewReportDetailResponseDTO of(
            InterviewSession session,
            DetailAnalysisReport report,
            CulturefitStyle culturefitStyle,
            List<String> skillTags
    ) {
        Map<String, Object> cultureAnalysis = report.getCultureAnalysis();
        List<AxisDetail> axes = toAxes(cultureAnalysis);
        return new InterviewReportDetailResponseDTO(
                session.getInterviewSessionId(),
                session.getJobPosting() == null ? null : session.getJobPosting().getPublicId(),
                session.getCreateTime(),
                new SkillFit(
                        report.getOverallScorePercentage(),
                        toCompetencies(report.getSkillAnalysis()),
                        skillTags == null ? List.of() : skillTags),
                new CultureFit(
                        culturefitStyle == null ? null : culturefitStyle.getDescription(),
                        toTopTwoAxes(axes, cultureAnalysis == null ? null : asMap(cultureAnalysis.get("culture_axis_scores"))),
                        axes));
    }

    /** criteria_summary.&lt;키&gt;.average_score(5점 척도)를 퍼센트로 바꾼다. 숫자가 아닌 역량은 뺀다. */
    private static List<Competency> toCompetencies(Map<String, Object> skillAnalysis) {
        Map<String, Object> criteriaSummary = skillAnalysis == null ? null : asMap(skillAnalysis.get("criteria_summary"));
        if (criteriaSummary == null) {
            return List.of();
        }

        List<Competency> competencies = new ArrayList<>();
        for (SkillCompetency competency : SkillCompetency.values()) {
            Map<String, Object> summary = asMap(criteriaSummary.get(competency.getKey()));
            if (summary != null && summary.get("average_score") instanceof Number averageScore) {
                competencies.add(new Competency(
                        competency.getKey(),
                        competency.getDisplayName(),
                        SkillCompetency.toPercentage(averageScore.doubleValue())));
            }
        }
        return competencies;
    }

    /** 서버가 파생 저장한 culture_axis_scores(0~1)와 extracted_culturefit(0~1)를 퍼센트로 바꾼다. */
    private static List<AxisDetail> toAxes(Map<String, Object> cultureAnalysis) {
        if (cultureAnalysis == null) {
            return List.of();
        }
        Map<String, Object> axisScores = asMap(cultureAnalysis.get("culture_axis_scores"));
        Map<String, Object> traits = asMap(cultureAnalysis.get("extracted_culturefit"));
        if (axisScores == null || traits == null) {
            return List.of();
        }

        List<AxisDetail> axes = new ArrayList<>();
        for (CultureAxis axis : CultureAxis.values()) {
            // AI가 보내지 않은 하위 가치는 0%로 채우지 않고 뺀다. 실제 0점과 구분하기 위해서다.
            List<SubTrait> subTraits = axis.getTraits().stream()
                    .filter(trait -> traits.get(trait) instanceof Number)
                    .map(trait -> new SubTrait(trait, toPercentage(traits.get(trait))))
                    .toList();
            axes.add(new AxisDetail(
                    axis.getKey(), axis.getDisplayName(), toPercentage(axisScores.get(axis.getKey())), subTraits));
        }
        return axes;
    }

    /**
     * 반올림 전 원점수(0~1)로 정렬한다. 0.844와 0.836처럼 반올림하면 같은 84가 되는 축도 구분하기 위해서다.
     * 원점수까지 같으면 CultureAxis 선언 순서가 앞선 축이 먼저다(안정 정렬).
     */
    private static List<AxisScore> toTopTwoAxes(List<AxisDetail> axes, Map<String, Object> axisScores) {
        return axes.stream()
                .sorted(Comparator.comparingDouble((AxisDetail axis) -> rawScore(axisScores, axis.key())).reversed())
                .limit(2)
                .map(axis -> new AxisScore(axis.key(), axis.name(), axis.percentage()))
                .toList();
    }

    /** 0~1 점수를 0~100 정수로 바꾼다. 값이 없거나 숫자가 아니면 0이다. */
    private static int toPercentage(Object score) {
        return score instanceof Number number ? (int) Math.round(number.doubleValue() * 100) : 0;
    }

    private static double rawScore(Map<String, Object> scores, String key) {
        return scores != null && scores.get(key) instanceof Number number ? number.doubleValue() : 0.0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
