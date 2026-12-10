package com.weiver.interview.service;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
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
    @DisplayName("상세는 역량 6개를 고정 순서의 퍼센트로, 4축과 하위 가치를 CultureAxis 순서의 퍼센트로 돌려준다")
    void getReport_BuildsProcessedReport() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant, 10L, "posting-a", "회사 A");
        InterviewSession session = session(applicant, posting, STARTED_AT);
        Map<String, Object> skill = Map.of(
                "overall_score", 4.4,
                "criteria_summary", Map.of(
                        "adaptability", Map.of("average_score", 2.7),
                        "collaboration", Map.of("average_score", 3.2),
                        "logic", Map.of("average_score", 4.8),
                        "problem_solving", Map.of("average_score", 3.7),
                        "consistency", Map.of("average_score", 4.05),
                        "learning", Map.of("average_score", 4.6)));
        Map<String, Object> culture = Map.of(
                "extracted_culturefit", Map.of(
                        "자기방향", 0.88, "자극", 0.84, "쾌락", 0.80,
                        "성취", 0.72, "권력", 0.80,
                        "안전", 0.41, "순응", 0.36, "전통", 0.37,
                        "호의", 0.64, "보편주의", 0.58),
                "culture_axis", Map.of("x_axis", 0.46, "y_axis", 0.15),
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
        assertThat(result.skillFit().overallScore()).isEqualTo(88);
        assertThat(result.skillFit().skillTags()).containsExactly("Jira", "Figma");
        assertThat(result.skillFit().competencies())
                .extracting(InterviewReportDetailResponseDTO.Competency::key,
                        InterviewReportDetailResponseDTO.Competency::name,
                        InterviewReportDetailResponseDTO.Competency::percentage)
                .containsExactly(
                        tuple("learning", "성장가능성", 92),
                        tuple("consistency", "일관성", 81),
                        tuple("problem_solving", "문제해결력", 74),
                        tuple("logic", "논리성", 96),
                        tuple("collaboration", "협업 및 팀워크", 64),
                        tuple("adaptability", "대처능력", 54));
        assertThat(result.cultureFit().culturefitStyle()).isEqualTo("공격적 혁신가");
        assertThat(result.cultureFit().axes())
                .extracting(InterviewReportDetailResponseDTO.AxisDetail::key,
                        InterviewReportDetailResponseDTO.AxisDetail::name,
                        InterviewReportDetailResponseDTO.AxisDetail::percentage)
                .containsExactly(
                        tuple("openness_to_change", "자율·혁신", 84),
                        tuple("self_enhancement", "성과·영향", 76),
                        tuple("conservation", "안정·질서", 38),
                        tuple("self_transcendence", "관계·공동체", 61));
        assertThat(result.cultureFit().axes().get(0).subTraits())
                .extracting(InterviewReportDetailResponseDTO.SubTrait::name,
                        InterviewReportDetailResponseDTO.SubTrait::percentage)
                .containsExactly(tuple("자기방향", 88), tuple("자극", 84), tuple("쾌락", 80));
        assertThat(result.cultureFit().topTwoAxes())
                .extracting(InterviewReportDetailResponseDTO.AxisScore::name,
                        InterviewReportDetailResponseDTO.AxisScore::percentage)
                .containsExactly(tuple("자율·혁신", 84), tuple("성과·영향", 76));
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
        assertThat(result.skillFit().skillTags()).isEmpty();
        assertThat(result.cultureFit().culturefitStyle()).isNull();
        assertThat(result.cultureFit().axes()).isEmpty();
        assertThat(result.cultureFit().topTwoAxes()).isEmpty();
    }

    @Test
    @DisplayName("AI가 보내지 않은 하위 가치는 0%로 채우지 않고 뺀다. 실제 0점은 남긴다")
    void getReport_OmitsMissingSubTraits() {
        // given: 자율·혁신 축에서 "쾌락"이 빠지고 "자극"은 실제 0점이다
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        Map<String, Object> culture = Map.of(
                "extracted_culturefit", Map.of("자기방향", 0.88, "자극", 0.0, "성취", 0.72),
                "culture_axis_scores", Map.of(
                        "openness_to_change", 0.44, "self_enhancement", 0.72,
                        "conservation", 0.0, "self_transcendence", 0.0));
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
                "extracted_culturefit", Map.of("자기방향", 0.8),
                "culture_axis_scores", Map.of(
                        "openness_to_change", 0.836, "self_enhancement", 0.844,
                        "conservation", 0.2, "self_transcendence", 0.5));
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
    @DisplayName("overall_score 환산 결과가 0~100을 벗어나면 null이다")
    void getReport_NullOverallScoreWhenOutOfRange() {
        // given: 0~100 척도로 온 값
        Applicant applicant = applicant();
        InterviewSession session = session(applicant, null, STARTED_AT);
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(report(applicant, session, Map.of("overall_score", 81), null)));
        given(technicalSkillReportRepository.findByApplicant_PublicId(APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when
        InterviewReportDetailResponseDTO result =
                interviewReportService.getReport(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(result.skillFit().overallScore()).isNull();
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
