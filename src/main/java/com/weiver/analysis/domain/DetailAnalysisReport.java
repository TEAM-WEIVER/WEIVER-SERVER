package com.weiver.analysis.domain;

import com.weiver.analysis.type.SkillCompetency;
import com.weiver.applicant.domain.Applicant;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.interview.domain.InterviewSession;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Map;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "detail_analysis_reports")
public class DetailAnalysisReport extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "report_id")
    private Long reportId;

    /**
     * /worker/evaluate_interview response 저장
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

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    @ToString.Exclude
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "interview_session_id", referencedColumnName = "interview_session_id", nullable = false, unique = true)
    private InterviewSession interviewSession;

    /**
     * 기술핏 총점({@code skill_analysis.overall_score}, 5점 척도)을 0~100 정수로 환산한 값.
     * 역량별 점수와 같은 환산식이다(#246).
     *
     * <p>값이 없거나 숫자가 아니거나, 환산 결과가 0~100을 벗어나면 null이다.
     * AI가 다른 척도로 보냈을 때 엉뚱한 점수를 화면에 내보내지 않기 위해서다.
     */
    public Integer getOverallScorePercentage() {
        if (skillAnalysis == null || !(skillAnalysis.get("overall_score") instanceof Number score)) {
            return null;
        }
        int percentage = SkillCompetency.toPercentage(score.doubleValue());
        return percentage >= 0 && percentage <= 100 ? percentage : null;
    }

    public void updateAnalysis(Map<String, Object> skillAnalysis, Map<String, Object> cultureAnalysis) {
        this.skillAnalysis = skillAnalysis;
        this.cultureAnalysis = cultureAnalysis;
    }
}
