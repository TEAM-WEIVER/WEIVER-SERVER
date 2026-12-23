package com.weiver.interview.service;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.applicant.domain.Applicant;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewReportDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewReportSummaryResponseDTO;
import com.weiver.interview.dto.response.InterviewTranscriptResponseDTO;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

@ExtendWith(MockitoExtension.class)
class InterviewReportServiceTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    @Mock private InterviewSessionRepository interviewSessionRepository;
    @Mock private DetailAnalysisReportRepository detailAnalysisReportRepository;
    @Mock private TechnicalSkillReportRepository technicalSkillReportRepository;
    @Spy private CulturefitAxisService culturefitAxisService = new CulturefitAxisService();

    @InjectMocks private InterviewReportService interviewReportService;

    @Test
    @DisplayName("목록은 공고별로 묶어 리포트 세션 수와 가장 최근 리포트 세션 ID를 돌려준다")
    void listReports_GroupsByPosting() {
        // given: 리포지토리는 최근 면접 시작순으로 준다
        Applicant applicant = applicant();
        ApplicantJobPosting postingA = posting(applicant, 10L, "posting-a", "회사 A");
        ApplicantJobPosting postingB = posting(applicant, 11L, "posting-b", "회사 B");
        InterviewSession newestA = session(applicant, postingA, STARTED_AT.plusDays(2));
        InterviewSession onlyB = session(applicant, postingB, STARTED_AT.plusDays(1));
        InterviewSession olderA = session(applicant, postingA, STARTED_AT);
        given(detailAnalysisReportRepository.findAllWithPostingByApplicantPublicId(APPLICANT_PUBLIC_ID))
                .willReturn(List.of(report(applicant, newestA, Map.of(), Map.of()),
                        report(applicant, onlyB, Map.of(), Map.of()),
                        report(applicant, olderA, Map.of(), Map.of())));

        // when
        List<InterviewReportSummaryResponseDTO> result = interviewReportService.listReports(APPLICANT_PUBLIC_ID);

        // then
        assertThat(result)
                .extracting(InterviewReportSummaryResponseDTO::postingPublicId,
                        InterviewReportSummaryResponseDTO::companyName,
                        InterviewReportSummaryResponseDTO::positionName,
                        InterviewReportSummaryResponseDTO::interviewCount,
                        InterviewReportSummaryResponseDTO::latestInterviewSessionId)
                .containsExactly(
                        tuple("posting-a", "회사 A", "백엔드", 2, newestA.getInterviewSessionId()),
                        tuple("posting-b", "회사 B", "백엔드", 1, onlyB.getInterviewSessionId()));
    }

    @Test
    @DisplayName("리포트가 하나도 없으면 빈 목록이다")
    void listReports_Empty() {
        // given
        given(detailAnalysisReportRepository.findAllWithPostingByApplicantPublicId(APPLICANT_PUBLIC_ID))
                .willReturn(List.of());

        // when & then
        assertThat(interviewReportService.listReports(APPLICANT_PUBLIC_ID)).isEmpty();
    }

    @Test
    @DisplayName("상세는 역량 6개를 고정 순서의 퍼센트와 근거 질문 코드로, 기술 정확성을 등급과 이유로, "
            + "4축은 저장된 culture_axis_scores 대신 10개 가치로 다시 계산한 퍼센트로 돌려준다")
    void getReport_BuildsProcessedReport() {
        // given: AI 평가 형식(criteria_summary 7개 기준의 score·rationale·evidence_ids, evidence[]). overall_score는 null이다
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant, 10L, "posting-a", "회사 A");
        InterviewSession session = session(applicant, posting, STARTED_AT);
        Map<String, Object> skill = new HashMap<>();
        skill.put("overall_score", null);
        skill.put("criteria_summary", Map.of(
                "adaptability", Map.of("score", 3, "evidence_ids", List.of("ev_0002")),
                "collaboration", Map.of("score", 3, "evidence_ids", List.of()),
                "logic", Map.of("score", 5, "evidence_ids", List.of("ev_0001")),
                "problem_solving", Map.of("score", 4, "evidence_ids", List.of("ev_0001", "ev_0002")),
                "consistency", Map.of("score", 4, "evidence_ids", List.of()),
                "learning", Map.of("score", 5, "rationale", "새 기술을 익힌 과정을 구체적으로 설명했습니다.",
                        "evidence_ids", List.of("ev_0002")),
                "technical_accuracy", Map.of("score", 4, "rationale", "REST API의 개념을 정확하게 설명했습니다.",
                        "evidence_ids", List.of("ev_0001"))));
        skill.put("evidence", List.of(
                Map.of("id", "ev_0001", "question_code", "S_01_00", "status", "active", "origin", "turn_observation"),
                Map.of("id", "ev_0002", "question_code", "S_02_00", "status", "active", "origin", "turn_observation")));
        Map<String, Object> culture = Map.of(
                "extracted_culturefit", Map.of(
                        "자기방향", 0.88, "자극", 0.84, "쾌락", 0.80,
                        "성취", 0.72, "권력", 0.80,
                        "안전", 0.41, "순응", 0.36, "전통", 0.37,
                        "호의", 0.64, "보편주의", 0.58),
                "culture_axis", Map.of("x_axis", 0.46, "y_axis", 0.15),
                // 축 매핑을 AI와 맞추기 전(쾌락이 자율·혁신)에 저장된 값이다. 화면 값은 이 값을 쓰지 않고 다시 계산한다
                "culture_axis_scores", Map.of(
                        "openness_to_change", 0.84, "self_enhancement", 0.76,
                        "conservation", 0.38, "self_transcendence", 0.61));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, skill, culture)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.of(TechnicalSkillReport.builder()
                        .applicant(applicant).skillTags(List.of("Jira", "Figma")).build()));

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.interviewSessionId()).isEqualTo(session.getInterviewSessionId());
        assertThat(result.postingPublicId()).isEqualTo("posting-a");
        assertThat(result.startedAt()).isEqualTo(STARTED_AT);
        // 7개 점수 5, 4, 4, 5, 3, 3, 4 → 평균 28/7 = 4.0 → 80
        assertThat(result.skillFit().overallScore()).isEqualTo(80);
        assertThat(result.skillFit().skillTags()).containsExactly("Jira", "Figma");
        assertThat(result.skillFit().competencies())
                .extracting(InterviewReportDetailResponseDTO.Competency::key,
                        InterviewReportDetailResponseDTO.Competency::name,
                        InterviewReportDetailResponseDTO.Competency::percentage,
                        InterviewReportDetailResponseDTO.Competency::evidenceQuestionCodes)
                .containsExactly(
                        tuple("learning", "성장가능성", 100, List.of("S_02_00")),
                        tuple("consistency", "일관성", 80, List.of()),
                        tuple("problem_solving", "문제해결력", 80, List.of("S_01_00", "S_02_00")),
                        tuple("logic", "논리성", 100, List.of("S_01_00")),
                        tuple("collaboration", "협업 및 팀워크", 60, List.of()),
                        tuple("adaptability", "대처능력", 60, List.of("S_02_00")));
        // 평가 이유는 rationale이 있는 역량만 채워지고, 없으면 null이다
        assertThat(result.skillFit().competencies())
                .extracting(InterviewReportDetailResponseDTO.Competency::description)
                .containsExactly("새 기술을 익힌 과정을 구체적으로 설명했습니다.", null, null, null, null, null);
        // 성장가능성과 논리성이 둘 다 100%이면 고정 표시 순서가 앞선 성장가능성이 먼저다
        assertThat(result.skillFit().competencySummary())
                .isEqualTo("가장 높게 평가된 역량은 성장가능성(100%), 논리성(100%)입니다.");
        assertThat(result.skillFit().technicalAccuracy().level()).isEqualTo(4);
        assertThat(result.skillFit().technicalAccuracy().description()).isEqualTo("REST API의 개념을 정확하게 설명했습니다.");
        assertThat(result.cultureFit().culturefitStyle()).isEqualTo("공격적 혁신가");
        assertThat(result.cultureFit().culturefitStyleDescription())
                .isEqualTo(CulturefitStyle.AGGRESSIVE_INNOVATOR.getSummary());
        // 축 점수는 10개 가치로 다시 계산한다(쾌락은 성과·영향, AI와 같음):
        // 자율·혁신 (0.88+0.84)/2=0.86, 성과·영향 (0.72+0.80+0.80)/3=0.773, 안정·질서 0.38, 관계·공동체 0.61
        assertThat(result.cultureFit().axes())
                .extracting(InterviewReportDetailResponseDTO.AxisDetail::key,
                        InterviewReportDetailResponseDTO.AxisDetail::name,
                        InterviewReportDetailResponseDTO.AxisDetail::percentage)
                .containsExactly(
                        tuple("openness_to_change", "자율·혁신", 86),
                        tuple("self_enhancement", "성과·영향", 77),
                        tuple("conservation", "안정·질서", 38),
                        tuple("self_transcendence", "관계·공동체", 61));
        assertThat(result.cultureFit().axes().get(0).subTraits())
                .extracting(InterviewReportDetailResponseDTO.SubTrait::name,
                        InterviewReportDetailResponseDTO.SubTrait::percentage)
                .containsExactly(tuple("자기방향", 88), tuple("자극", 84));
        assertThat(result.cultureFit().axes().get(1).subTraits())
                .extracting(InterviewReportDetailResponseDTO.SubTrait::name,
                        InterviewReportDetailResponseDTO.SubTrait::percentage)
                .containsExactly(tuple("성취", 72), tuple("권력", 80), tuple("쾌락", 80));
        assertThat(result.cultureFit().topTwoAxes())
                .extracting(InterviewReportDetailResponseDTO.AxisScore::name,
                        InterviewReportDetailResponseDTO.AxisScore::percentage)
                .containsExactly(tuple("자율·혁신", 86), tuple("성과·영향", 77));
    }

    @Test
    @DisplayName("상세는 값이 비어 있어도 실패하지 않는다: 점수·스타일은 null, 역량·축·키워드는 빈 목록이다")
    void getReport_HandlesMissingValues() {
        // given: 공고 없는 기존 세션, 내용이 빈 리포트, 기술 리포트 없음
        Applicant applicant = applicant();
        InterviewSession legacy = session(applicant, null, STARTED_AT);
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                legacy.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(legacy));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(legacy.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, legacy, Map.of(), null)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, legacy.getInterviewSessionId());

        // then
        assertThat(result.postingPublicId()).isNull();
        assertThat(result.skillFit().overallScore()).isNull();
        assertThat(result.skillFit().competencies()).isEmpty();
        assertThat(result.skillFit().competencySummary()).isNull();
        assertThat(result.skillFit().technicalAccuracy().level()).isNull();
        assertThat(result.skillFit().technicalAccuracy().description()).isNull();
        assertThat(result.skillFit().skillTags()).isEmpty();
        assertThat(result.cultureFit().culturefitStyle()).isNull();
        assertThat(result.cultureFit().culturefitStyleDescription()).isNull();
        assertThat(result.cultureFit().axes()).isEmpty();
        assertThat(result.cultureFit().topTwoAxes()).isEmpty();
    }

    @Test
    @DisplayName("AI가 보내지 않은 하위 가치는 0%로 채우지 않고 뺀다. 실제 0점은 남긴다")
    void getReport_OmitsMissingSubTraits() {
        // given: 성과·영향 축에서 "권력"·"쾌락"이 빠지고, 자율·혁신의 "자극"은 실제 0점이다
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> culture = Map.of(
                "extracted_culturefit", Map.of("자기방향", 0.88, "자극", 0.0, "성취", 0.72));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, Map.of(), culture)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.cultureFit().axes()).hasSize(4);
        assertThat(result.cultureFit().axes().get(0).subTraits())
                .extracting(InterviewReportDetailResponseDTO.SubTrait::name,
                        InterviewReportDetailResponseDTO.SubTrait::percentage)
                .containsExactly(tuple("자기방향", 88), tuple("자극", 0));
        assertThat(result.cultureFit().axes().get(1).subTraits())
                .extracting(InterviewReportDetailResponseDTO.SubTrait::name)
                .containsExactly("성취");
        assertThat(result.cultureFit().axes().get(2).subTraits()).isEmpty();
    }

    @Test
    @DisplayName("상위 2축은 반올림 전 원점수로 고른다: 둘 다 84%여도 원점수가 높은 축이 먼저다")
    void getReport_RanksTopTwoAxesByRawScore() {
        // given: 자율·혁신 0.836, 성과·영향 0.844 → 둘 다 84%이지만 성과·영향이 높다
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> culture = Map.of(
                "extracted_culturefit", Map.of(
                        "자기방향", 0.836, "자극", 0.836,
                        "성취", 0.844, "권력", 0.844, "쾌락", 0.844,
                        "안전", 0.2, "순응", 0.2, "전통", 0.2,
                        "호의", 0.5, "보편주의", 0.5));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, Map.of(), culture)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.cultureFit().topTwoAxes())
                .extracting(InterviewReportDetailResponseDTO.AxisScore::name,
                        InterviewReportDetailResponseDTO.AxisScore::percentage)
                .containsExactly(tuple("성과·영향", 84), tuple("자율·혁신", 84));
    }

    @Test
    @DisplayName("근거 부족으로 점수가 없는 역량은 빠지고, 기술 정확성은 등급 없이 이유만 남는다")
    void getReport_OmitsUnscoredCriteria() {
        // given: 논리성만 점수가 있고, 기술 정확성과 성장가능성은 not_observed다
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> technicalAccuracy = new HashMap<>();
        technicalAccuracy.put("score", null);
        technicalAccuracy.put("assessment_status", "not_observed");
        technicalAccuracy.put("rationale", "기술 개념을 직접 묻지 않아 측정하지 못했습니다.");
        Map<String, Object> learning = new HashMap<>();
        learning.put("score", null);
        learning.put("assessment_status", "not_observed");
        Map<String, Object> skill = Map.of("criteria_summary", Map.of(
                "logic", Map.of("score", 4), "learning", learning, "technical_accuracy", technicalAccuracy));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, skill, null)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.skillFit().overallScore()).isEqualTo(80);
        assertThat(result.skillFit().competencies())
                .extracting(InterviewReportDetailResponseDTO.Competency::key)
                .containsExactly("logic");
        // 점수가 있는 역량이 1개면 요약 문장도 1개로 만든다
        assertThat(result.skillFit().competencySummary()).isEqualTo("가장 높게 평가된 역량은 논리성(80%)입니다.");
        assertThat(result.skillFit().technicalAccuracy().level()).isNull();
        assertThat(result.skillFit().technicalAccuracy().description()).isEqualTo("기술 개념을 직접 묻지 않아 측정하지 못했습니다.");
    }

    @Test
    @DisplayName("역량 요약 문장은 표시 순서가 아니라 퍼센트가 높은 순으로 상위 2개를 고른다")
    void getReport_SummarizesTopTwoCompetenciesByPercentage() {
        // given: 표시 순서는 성장가능성 → 논리성 → 대처능력이지만 퍼센트는 대처능력 100, 논리성 80, 성장가능성 60이다
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> skill = Map.of("criteria_summary", Map.of(
                "learning", Map.of("score", 3), "logic", Map.of("score", 4), "adaptability", Map.of("score", 5)));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, skill, null)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.skillFit().competencySummary())
                .isEqualTo("가장 높게 평가된 역량은 대처능력(100%), 논리성(80%)입니다.");
    }

    @Test
    @DisplayName("구형 평가 형식(average_score, 숫자 overall_score)으로 저장된 리포트는 점수 없음으로 내보낸다")
    void getReport_IgnoresLegacyEvaluationFormat() {
        // given: AI 새 평가 형식 이전에 저장된 리포트
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> legacySkill = Map.of(
                "overall_score", 0.82,
                "criteria_summary", Map.of("logic", Map.of("average_score", 4.5)));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, legacySkill, null)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.skillFit().overallScore()).isNull();
        assertThat(result.skillFit().competencies()).isEmpty();
        assertThat(result.skillFit().technicalAccuracy().level()).isNull();
    }

    @Test
    @DisplayName("리포트가 아직 없는 세션이면 DETAIL_ANALYSIS_REPORT_NOT_FOUND다")
    void getReport_RejectsSessionWithoutReport() {
        // given
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.DETAIL_ANALYSIS_REPORT_NOT_FOUND);
        then(technicalSkillReportRepository).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("없거나 타인의 세션이면 상세와 스크립트 모두 INTERVIEW_SESSION_NOT_FOUND이고 리포트를 조회하지 않는다")
    void getReportAndTranscript_RejectMissingOrOthersSession() {
        // given
        UUID sessionId = UUID.randomUUID();
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(sessionId, APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> interviewReportService.getReport(APPLICANT_PUBLIC_ID, sessionId))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        assertThatThrownBy(() -> interviewReportService.getTranscript(APPLICANT_PUBLIC_ID, sessionId))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        then(detailAnalysisReportRepository).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("스크립트는 질문 코드 접두어 S_는 기술, C_는 컬처로 나누고 저장 순서를 지킨다")
    void getTranscript_SplitsByQuestionCodePrefix() {
        // given
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        ReflectionTestUtils.setField(session, "transcript", Arrays.asList(
                new InterviewTurnDTO("S_01_00", 1, "기술 질문 1", "기술 답변 1"),
                new InterviewTurnDTO("C_01_00", 2, "컬처 질문 1", "컬처 답변 1"),
                new InterviewTurnDTO("S_02_00", 3, "기술 질문 2", "기술 답변 2"),
                new InterviewTurnDTO(null, 4, "코드 없는 질문", "답변")));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));

        // when
        InterviewTranscriptResponseDTO result =
                interviewReportService.getTranscript(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.interviewSessionId()).isEqualTo(session.getInterviewSessionId());
        assertThat(result.skill()).extracting(InterviewTurnDTO::questionCode).containsExactly("S_01_00", "S_02_00");
        assertThat(result.culture()).extracting(InterviewTurnDTO::questionCode).containsExactly("C_01_00");
    }

    private Applicant applicant() {
        return Applicant.builder().applicantId(1L).publicId(APPLICANT_PUBLIC_ID).build();
    }

    private ApplicantJobPosting posting(Applicant applicant, Long id, String publicId, String companyName) {
        return ApplicantJobPosting.builder()
                .jobPostingId(id)
                .publicId(publicId)
                .applicant(applicant)
                .companyName(companyName)
                .positionName("백엔드")
                .description("공고 내용")
                .build();
    }

    private InterviewSession session(Applicant applicant, ApplicantJobPosting posting, LocalDateTime createTime) {
        InterviewSession session = InterviewSession.builder()
                .applicant(applicant)
                .jobPosting(posting)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.REPORT_COMPLETED)
                .build();
        ReflectionTestUtils.setField(session, "createTime", createTime);
        return session;
    }

    private DetailAnalysisReport report(Applicant applicant, InterviewSession session,
                                        Map<String, Object> skill, Map<String, Object> culture) {
        return DetailAnalysisReport.builder()
                .applicant(applicant).interviewSession(session)
                .skillAnalysis(skill).cultureAnalysis(culture).build();
    }
}
