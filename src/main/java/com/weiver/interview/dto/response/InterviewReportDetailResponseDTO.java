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
import java.util.stream.Collectors;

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
            @Schema(description = "기술핏 총점(0~100 척도 정수). 역량 6개와 기술 정확성, 7개 기준 중 점수가 있는 기준의 평균(1~5)을 "
                    + "환산한 값이라 실제 범위는 20~100이다. 점수가 있는 기준이 없으면 null", nullable = true, example = "83")
            @JsonProperty("overall_score")
            Integer overallScore,

            @Schema(description = "역량별 점수. 성장가능성, 일관성, 문제해결력, 논리성, 협업 및 팀워크, 대처능력 순서로 고정이다. "
                    + "AI가 근거 부족으로 점수를 주지 않은 역량은 빠진다")
            @JsonProperty("competencies")
            List<Competency> competencies,

            @Schema(description = "역량 요약 문장. 점수가 있는 역량 중 퍼센트가 높은 상위 2개로 서버가 만든다. "
                    + "퍼센트가 같으면 `competencies` 순서가 앞선 역량이 먼저다. 점수가 있는 역량이 1개면 1개로 만들고, 없으면 null",
                    nullable = true, example = "가장 높게 평가된 역량은 성장가능성(100%), 논리성(100%)입니다.")
            @JsonProperty("competency_summary")
            String competencySummary,

            @Schema(description = "기술 정확성. 객체는 항상 있고, 값이 없으면 안의 필드가 null이다")
            @JsonProperty("technical_accuracy")
            TechnicalAccuracy technicalAccuracy,

            @Schema(description = "이 면접에서 나온 기술스택 키워드. 다시 면접해도 바뀌지 않는다. "
                    + "나온 키워드가 없거나 면접별 저장 이전의 리포트면 빈 배열이다", example = "[\"Java\", \"Spring\"]")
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

            @Schema(description = "역량 점수(1~5 정수)를 퍼센트로 환산한 값(×20). 20, 40, 60, 80, 100 중 하나다", example = "80")
            @JsonProperty("percentage")
            int percentage,

            @Schema(description = "AI의 평가 이유 문장(`criteria_summary.<키>.rationale`). 리포트에 값이 없으면 null",
                    nullable = true, example = "새로운 기술을 익힌 과정을 구체적인 학습 방법과 함께 설명했습니다.")
            @JsonProperty("description")
            String description,

            @Schema(description = "이 역량의 근거가 된 질문 코드. 스크립트 API(`/transcript`)의 `skill[].question_code`와 같은 값이다. "
                    + "AI 근거 목록 순서이며 질문 순서와 다를 수 있다. 중복은 한 번만 들어간다. "
                    + "근거가 모두 계획에 없던 질문이면 빈 배열이다", example = "[\"S_01_00\", \"S_03_00\"]")
            @JsonProperty("evidence_question_codes")
            List<String> evidenceQuestionCodes
    ) {
    }

    @Schema(description = "기술 정확성")
    public record TechnicalAccuracy(
            @Schema(description = "기술 정확성 등급(1~5). 화면의 LV.N이다. AI가 근거 부족으로 점수를 주지 않았으면 null",
                    nullable = true, example = "4")
            @JsonProperty("level")
            Integer level,

            @Schema(description = "AI의 평가 이유 문장. `level`이 null이면 측정하지 못한 이유다. 리포트에 값이 없으면 null",
                    nullable = true,
                    example = "REST API의 개념과 HTTP 메서드의 역할을 정확하게 설명했습니다.")
            @JsonProperty("description")
            String description
    ) {
    }

    @Schema(description = "컬처핏 요약")
    public record CultureFit(
            @Schema(description = "이 세션의 컬처핏 좌표로 판정한 스타일. 공격적 혁신가, 포용적 혁신가, 전략적 수호자, 안정적 조력가 중 하나. "
                    + "좌표가 없으면 null", nullable = true, example = "공격적 혁신가")
            @JsonProperty("culturefit_style")
            String culturefitStyle,

            @Schema(description = "컬처핏 스타일 설명문. 스타일마다 고정된 문장이다. `culturefit_style`이 null이면 null",
                    nullable = true,
                    example = "명확한 목표가 주어지면 스스로 실행 방식을 설계하고, 빠르게 행동해 결과를 만들어내는 지원자입니다.")
            @JsonProperty("culturefit_style_description")
            String culturefitStyleDescription,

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
     * @param axisScores      10개 가치로 계산한 축별 원점수 평균(0~1, 키는 CultureAxis key). 가치가 없으면 null
     */
    public static InterviewReportDetailResponseDTO of(
            InterviewSession session,
            DetailAnalysisReport report,
            CulturefitStyle culturefitStyle,
            Map<String, Double> axisScores
    ) {
        Map<String, Object> cultureAnalysis = report.getCultureAnalysis();
        Map<String, Object> traits = cultureAnalysis == null ? null : asMap(cultureAnalysis.get("extracted_culturefit"));
        List<AxisDetail> axes = toAxes(axisScores, traits);
        List<Competency> competencies = toCompetencies(report);
        return new InterviewReportDetailResponseDTO(
                session.getInterviewSessionId(),
                session.getJobPosting() == null ? null : session.getJobPosting().getPublicId(),
                session.getCreateTime(),
                new SkillFit(
                        report.getOverallScorePercentage(),
                        competencies,
                        toCompetencySummary(competencies),
                        new TechnicalAccuracy(
                                report.getCriterionScore(SkillCompetency.TECHNICAL_ACCURACY_KEY),
                                report.getCriterionRationale(SkillCompetency.TECHNICAL_ACCURACY_KEY)),
                        report.getSkillTags() == null ? List.of() : report.getSkillTags()),
                new CultureFit(
                        culturefitStyle == null ? null : culturefitStyle.getDescription(),
                        culturefitStyle == null ? null : culturefitStyle.getSummary(),
                        toTopTwoAxes(axes, axisScores),
                        axes));
    }

    /** criteria_summary.&lt;키&gt;.score(1~5)를 퍼센트로 바꾸고 근거 질문 코드를 붙인다. 점수가 없는 역량은 뺀다. */
    private static List<Competency> toCompetencies(DetailAnalysisReport report) {
        List<Competency> competencies = new ArrayList<>();
        for (SkillCompetency competency : SkillCompetency.values()) {
            Integer score = report.getCriterionScore(competency.getKey());
            if (score != null) {
                competencies.add(new Competency(
                        competency.getKey(),
                        competency.getDisplayName(),
                        SkillCompetency.toPercentage(score),
                        report.getCriterionRationale(competency.getKey()),
                        report.getEvidenceQuestionCodes(competency.getKey())));
            }
        }
        return competencies;
    }

    private static String toCompetencySummary(List<Competency> competencies) {
        if (competencies.isEmpty()) {
            return null;
        }
        String top = competencies.stream()
                .sorted(Comparator.comparingInt(Competency::percentage).reversed())
                .limit(2)
                .map(competency -> competency.name() + "(" + competency.percentage() + "%)")
                .collect(Collectors.joining(", "));
        return "가장 높게 평가된 역량은 " + top + "입니다.";
    }

    /** 축별 원점수 평균(0~1)과 extracted_culturefit(0~1)를 퍼센트로 바꾼다. */
    private static List<AxisDetail> toAxes(Map<String, Double> axisScores, Map<String, Object> traits) {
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
    private static List<AxisScore> toTopTwoAxes(List<AxisDetail> axes, Map<String, Double> axisScores) {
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

    private static double rawScore(Map<String, Double> scores, String key) {
        return scores != null && scores.get(key) != null ? scores.get(key) : 0.0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
