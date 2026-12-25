package com.weiver.analysis.domain;

import com.weiver.analysis.type.SkillCompetency;
import com.weiver.applicant.domain.Applicant;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.interview.domain.InterviewSession;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "detail_analysis_reports")
public class DetailAnalysisReport extends BaseTimeEntity {

    // skill_analysis(AI EvidenceReport) jsonb의 키. 평가 형식이 바뀌면 여기만 고친다. 수신 검증(InterviewFlowService)도 같은 키를 쓴다.
    /** 평가 완료 상태({@code complete} / {@code partial} / {@code failed}). */
    public static final String EVALUATION_STATUS = "status";
    public static final String EVALUATION_STATUS_COMPLETE = "complete";
    /** 기준별 평가. 키는 {@link SkillCompetency#ASSESSMENT_CRITERIA_KEYS}다. */
    public static final String CRITERIA_SUMMARY = "criteria_summary";
    public static final String CRITERION_SCORE = "score";
    public static final String CRITERION_RATIONALE = "rationale";
    public static final String CRITERION_EVIDENCE_IDS = "evidence_ids";
    /** 근거 목록. 각 항목의 키는 {@code id}, {@code question_code}다. */
    public static final String EVIDENCE = "evidence";
    public static final String EVIDENCE_ID = "id";
    public static final String EVIDENCE_QUESTION_CODE = "question_code";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "report_id")
    private Long reportId;

    /**
     * INTERVIEW_REPORT_COMPLETED 이벤트의 {@code evaluation} 원문(AI EvidenceReport) 저장.
     * {@code criteria_summary}(7개 기준 평가)와 {@code evidence[]}가 들어 있고 {@code overall_score}는 항상 null이다.
     * */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "skill_analysis", columnDefinition = "jsonb")
    private Map<String, Object> skillAnalysis; // 기술핏 분석 결과

    /**
     * /worker/insert/interview_result response 저장
     * */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "culture_analysis", columnDefinition = "jsonb")
    private Map<String, Object> cultureAnalysis; // 컬처핏 분석 결과

    /**
     * INTERVIEW_REPORT_COMPLETED 이벤트의 {@code skill_tags}. 이 면접에서 나온 태그이며 다른 면접이 바꾸지 않는다(#281).
     * 태그가 없으면 빈 목록이고, null은 이 컬럼이 생기기 전에 저장된 리포트다.
     * */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "skill_tags", columnDefinition = "jsonb")
    private List<String> skillTags; // 이 면접의 스킬 태그

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    @ToString.Exclude
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "interview_session_id", referencedColumnName = "interview_session_id", nullable = false, unique = true)
    private InterviewSession interviewSession;

    /**
     * 기술핏 총점(0~100 척도 정수, 실제 범위 20~100). AI의 {@code overall_score}는 항상 null이라 서버가 계산한다(#246).
     *
     * <p>역량 6개와 기술 정확성, 모두 7개 기준({@link SkillCompetency#ASSESSMENT_CRITERIA_KEYS}) 중 점수가 있는 기준의
     * 평균을 환산한다. 점수가 있는 기준이 하나도 없으면 null이다.
     */
    public Integer getOverallScorePercentage() {
        double sum = 0;
        int count = 0;
        for (String criterion : SkillCompetency.ASSESSMENT_CRITERIA_KEYS) {
            Integer score = getCriterionScore(criterion);
            if (score != null) {
                sum += score;
                count++;
            }
        }
        return count == 0 ? null : SkillCompetency.toPercentage(sum / count);
    }

    /**
     * 기준별 점수({@code criteria_summary.<키>.score}, 1~5 정수).
     *
     * <p>AI는 근거가 부족한 기준({@code assessment_status}가 {@code scored}가 아님)에 점수를 주지 않는다.
     * 값이 없거나, 정수가 아니거나(소수 포함), 1~5를 벗어나면 null이다. AI는 정수만 보낸다.
     * #251부터 수신 시점에 점수 형식을 검증하므로, 이 null 처리는 #251 이전 저장분을 위한 방어다.
     */
    public Integer getCriterionScore(String criterionKey) {
        Map<String, Object> criterion = criterion(criterionKey);
        return criterion == null ? null : SkillCompetency.toScore(criterion.get(CRITERION_SCORE));
    }

    /** 기준별 평가 이유({@code criteria_summary.<키>.rationale}). 없거나 비어 있으면 null이다. */
    public String getCriterionRationale(String criterionKey) {
        Map<String, Object> criterion = criterion(criterionKey);
        if (criterion == null || !(criterion.get(CRITERION_RATIONALE) instanceof String rationale) || rationale.isBlank()) {
            return null;
        }
        return rationale;
    }

    /**
     * 기준의 근거가 된 질문 코드 목록.
     *
     * <p>{@code criteria_summary.<키>.evidence_ids}가 가리키는 {@code evidence[]} 항목의 {@code question_code}를
     * {@code evidence[]} 순서대로 모은다. 이 순서는 질문 순서와 다를 수 있다(비교 앵커는 뒤 턴을 평가할 때 추가된다).
     * 중복은 한 번만 넣고, 질문 코드가 없는 근거(계획에 없던 질문)는 뺀다.
     *
     * <p>AI가 {@code evidence_ids}에 active 상태의 같은 기준 근거만 남기므로 {@code status}는 다시 거르지 않는다.
     * 비교 앵커({@code origin=comparison_anchor}, 일관성 평가 등에서 비교 대상이 된 이전 답변)도 그 기준의 근거로
     * 남아 있으면 포함한다. 점수가 있어도 근거가 모두 계획에 없던 질문이면 빈 목록이다.
     */
    public List<String> getEvidenceQuestionCodes(String criterionKey) {
        Map<String, Object> criterion = criterion(criterionKey);
        if (criterion == null || !(criterion.get(CRITERION_EVIDENCE_IDS) instanceof List<?> evidenceIds)
                || !(skillAnalysis.get(EVIDENCE) instanceof List<?> evidence)) {
            return List.of();
        }

        Set<String> questionCodes = new LinkedHashSet<>();
        for (Object item : evidence) {
            if (item instanceof Map<?, ?> record
                    && evidenceIds.contains(record.get(EVIDENCE_ID))
                    && record.get(EVIDENCE_QUESTION_CODE) instanceof String questionCode) {
                questionCodes.add(questionCode);
            }
        }
        return List.copyOf(questionCodes);
    }

    private Map<String, Object> criterion(String criterionKey) {
        if (skillAnalysis == null || !(skillAnalysis.get(CRITERIA_SUMMARY) instanceof Map<?, ?> summary)) {
            return null;
        }
        return asMap(summary.get(criterionKey));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    public void updateAnalysis(
            Map<String, Object> skillAnalysis, Map<String, Object> cultureAnalysis, List<String> skillTags) {
        this.skillAnalysis = skillAnalysis;
        this.cultureAnalysis = cultureAnalysis;
        this.skillTags = skillTags;
    }
}
