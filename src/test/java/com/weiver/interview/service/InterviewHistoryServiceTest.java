package com.weiver.interview.service;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.applicant.domain.Applicant;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class InterviewHistoryServiceTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    @Mock private ApplicantJobPostingService applicantJobPostingService;
    @Mock private InterviewSessionRepository interviewSessionRepository;
    @Mock private DetailAnalysisReportRepository detailAnalysisReportRepository;

    @InjectMocks private InterviewHistoryService interviewHistoryService;

    @Test
    @DisplayName("V2: 공고별 목록은 본인 공고 확인 뒤 리포지토리 순서대로 세션 ID·시작 시각·상태 원문을 돌려준다")
    void listByPosting_ReturnsSessionsInRepositoryOrder() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        InterviewSession newer = session(applicant, posting, InterviewSessionStatus.REPORT_COMPLETED, STARTED_AT.plusHours(1));
        InterviewSession older = session(applicant, posting, InterviewSessionStatus.FINISHED, STARTED_AT);
        given(applicantJobPostingService.requireOwnedPostingIncludingDeleted(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willReturn(posting);
        given(interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(posting))
                .willReturn(List.of(newer, older));

        // when
        List<InterviewSessionSummaryResponseDTO> result =
                interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID);

        // then
        assertThat(result).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                .containsExactly(newer.getInterviewSessionId(), older.getInterviewSessionId());
        assertThat(result).extracting(InterviewSessionSummaryResponseDTO::status)
                .containsExactly("REPORT_COMPLETED", "FINISHED");
        assertThat(result).extracting(InterviewSessionSummaryResponseDTO::startedAt)
                .containsExactly(STARTED_AT.plusHours(1), STARTED_AT);
    }

    @Test
    @DisplayName("#246: 리포트가 있는 세션에는 기준 점수 평균을 0~100으로 환산한 overall_score를 붙이고, 리포트가 없으면 null이다")
    void listByPosting_AttachesOverallScore() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        InterviewSession withReport = session(applicant, posting, InterviewSessionStatus.REPORT_COMPLETED, STARTED_AT.plusHours(1));
        InterviewSession withoutReport = session(applicant, posting, InterviewSessionStatus.FINISHED, STARTED_AT);
        given(applicantJobPostingService.requireOwnedPostingIncludingDeleted(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willReturn(posting);
        given(interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(posting))
                .willReturn(List.of(withReport, withoutReport));
        given(detailAnalysisReportRepository.findAllByInterviewSession_JobPosting(posting))
                .willReturn(List.of(DetailAnalysisReport.builder()
                        .applicant(applicant).interviewSession(withReport)
                        .skillAnalysis(Map.of("criteria_summary", Map.of(
                                "learning", Map.of("score", 5),
                                "logic", Map.of("score", 4),
                                "technical_accuracy", Map.of("score", 4)))).build()));

        // when
        List<InterviewSessionSummaryResponseDTO> result =
                interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID);

        // then: 점수 5, 4, 4 → 평균 4.333… → 87
        assertThat(result).extracting(InterviewSessionSummaryResponseDTO::overallScore)
                .containsExactly(87, null);
    }

    @Test
    @DisplayName("V2: 공고에 세션이 없으면 빈 목록이다")
    void listByPosting_ReturnsEmptyList() {
        // given
        ApplicantJobPosting posting = posting(applicant());
        given(applicantJobPostingService.requireOwnedPostingIncludingDeleted(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).willReturn(posting);
        given(interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(posting))
                .willReturn(List.of());

        // when & then
        assertThat(interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).isEmpty();
    }

    @Test
    @DisplayName("V2: 타인·미존재 공고면 JOB_POSTING_NOT_FOUND이고 세션을 조회하지 않는다")
    void listByPosting_RejectsNotOwnedPosting() {
        // given
        given(applicantJobPostingService.requireOwnedPostingIncludingDeleted(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        // when & then
        assertThatThrownBy(() -> interviewHistoryService.listByPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
        verifyNoInteractions(interviewSessionRepository);
    }

    @Test
    @DisplayName("V2: 상세는 리포트 행이 있으면 skill_analysis·culture_analysis를 그대로 담는다")
    void getDetail_WithReport() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        InterviewSession session = session(applicant, posting, InterviewSessionStatus.REPORT_COMPLETED, STARTED_AT);
        Map<String, Object> skill = Map.of("criteria_summary", Map.of("logic", Map.of("score", 4)));
        Map<String, Object> culture = Map.of("culture_axis", Map.of("x_axis", 0.2, "y_axis", -0.1));
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                session.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(session));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(DetailAnalysisReport.builder()
                        .applicant(applicant).interviewSession(session)
                        .skillAnalysis(skill).cultureAnalysis(culture).build()));

        // when
        InterviewSessionDetailResponseDTO detail =
                interviewHistoryService.getDetail(APPLICANT_PUBLIC_ID, session.getInterviewSessionId());

        // then
        assertThat(detail.interviewSessionId()).isEqualTo(session.getInterviewSessionId());
        assertThat(detail.postingPublicId()).isEqualTo(POSTING_PUBLIC_ID);
        assertThat(detail.status()).isEqualTo("REPORT_COMPLETED");
        assertThat(detail.startedAt()).isEqualTo(STARTED_AT);
        assertThat(detail.report().skillAnalysis()).isEqualTo(skill);
        assertThat(detail.report().cultureAnalysis()).isEqualTo(culture);
    }

    @Test
    @DisplayName("V2: 리포트 행이 없으면 상태가 REPORT_COMPLETED여도 report는 null이고, 공고 없는 기존 세션은 posting_public_id가 null이다")
    void getDetail_WithoutReport_LegacySession() {
        // given
        Applicant applicant = applicant();
        InterviewSession legacy = session(applicant, null, InterviewSessionStatus.REPORT_COMPLETED, STARTED_AT);
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(
                legacy.getInterviewSessionId(), APPLICANT_PUBLIC_ID)).willReturn(Optional.of(legacy));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(legacy.getInterviewSessionId()))
                .willReturn(Optional.empty());

        // when
        InterviewSessionDetailResponseDTO detail =
                interviewHistoryService.getDetail(APPLICANT_PUBLIC_ID, legacy.getInterviewSessionId());

        // then
        assertThat(detail.postingPublicId()).isNull();
        assertThat(detail.status()).isEqualTo("REPORT_COMPLETED");
        assertThat(detail.report()).isNull();
    }

    @Test
    @DisplayName("V2: 없거나 타인의 세션이면 INTERVIEW_SESSION_NOT_FOUND이고 리포트를 조회하지 않는다")
    void getDetail_RejectsMissingOrOthersSession() {
        // given
        UUID sessionId = UUID.randomUUID();
        given(interviewSessionRepository.findByInterviewSessionIdAndApplicant_PublicId(sessionId, APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> interviewHistoryService.getDetail(APPLICANT_PUBLIC_ID, sessionId))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        then(detailAnalysisReportRepository).shouldHaveNoInteractions();
    }

    private Applicant applicant() {
        return Applicant.builder().applicantId(1L).publicId(APPLICANT_PUBLIC_ID).build();
    }

    private ApplicantJobPosting posting(Applicant applicant) {
        return ApplicantJobPosting.builder()
                .jobPostingId(10L)
                .publicId(POSTING_PUBLIC_ID)
                .applicant(applicant)
                .companyName("회사 A")
                .positionName("백엔드")
                .description("공고 내용")
                .build();
    }

    private InterviewSession session(Applicant applicant, ApplicantJobPosting posting,
                                     InterviewSessionStatus status, LocalDateTime createTime) {
        InterviewSession session = InterviewSession.builder()
                .applicant(applicant)
                .jobPosting(posting)
                .quarter("2026Q4")
                .sessionStatus(status)
                .build();
        ReflectionTestUtils.setField(session, "createTime", createTime);
        return session;
    }
}
