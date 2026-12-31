package com.weiver.interview.service;

import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.repository.CultureReportRepository;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.analysis.type.SkillCompetency;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.metrics.AiRoundtripMetrics;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.request.InterviewAnswerSubmitRequest;
import com.weiver.interview.dto.request.InterviewStartRequest;
import com.weiver.interview.dto.response.InterviewAnalysisSubmitResponse;
import com.weiver.interview.dto.response.InterviewStartResponse;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.interview.dto.response.InterviewWebSocketMessageResponse;
import com.weiver.interview.event.dto.InterviewQuestionGeneratedData;
import com.weiver.interview.event.dto.InterviewQuestionRequestedData;
import com.weiver.interview.event.dto.InterviewReportCompletedData;
import com.weiver.interview.event.dto.InterviewReportCompletedData.CultureAxisData;
import com.weiver.interview.event.dto.InterviewTranscriptSaveRequestedData;
import com.weiver.interview.event.dto.InterviewTranscriptSavedData;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.service.InterviewFlowService.RecoveryResult;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.InterviewReadiness;
import com.weiver.jobposting.service.InterviewReadinessService;
import com.weiver.jobposting.type.PostingAnalysisGuidanceType;
import com.weiver.jobposting.type.PostingAnalysisProgressStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class InterviewFlowServiceTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";

    /** AI payload의 extracted_culturefit 예시(Schwartz 10개 가치, 0~1). */
    private static final Map<String, Double> EXTRACTED_CULTUREFIT = Map.of(
            "자기방향", 0.72,
            "자극", 0.55,
            "쾌락", 0.31,
            "성취", 0.84,
            "권력", 0.22,
            "안전", 0.61,
            "순응", 0.48,
            "전통", 0.35,
            "호의", 0.76,
            "보편주의", 0.69
    );

    /** 사유별 거절 안내. 클라이언트에 그대로 보이는 문구라 값을 고정한다. */
    private static final Map<PostingAnalysisGuidanceType, String> REJECTION_MESSAGES = Map.of(
            PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED,
            "공고 분석을 시작하지 않았습니다. 분석을 완료한 뒤 면접을 진행해 주세요.",
            PostingAnalysisGuidanceType.ANALYSIS_IN_PROGRESS,
            "공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요.",
            PostingAnalysisGuidanceType.JD_ANALYSIS_FAILED,
            "공고 내용 분석에 실패했습니다. 분석을 다시 요청해 주세요.",
            PostingAnalysisGuidanceType.JD_CONTENT_INSUFFICIENT,
            "공고 내용이 부족합니다. 자격요건과 주요업무를 보완한 뒤 분석을 다시 요청해 주세요.",
            PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED,
            "지원 서류 분석에 실패했습니다. 분석을 다시 요청해 주세요.",
            PostingAnalysisGuidanceType.PORTFOLIO_NOT_ANALYZED,
            "포트폴리오를 분석하지 못했습니다. 포트폴리오 파일을 확인한 뒤 분석을 다시 요청해 주세요.",
            PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED,
            "지원 직군과 직무를 확인하지 못했습니다. 지원 서류를 보완한 뒤 분석을 다시 요청해 주세요.");

    private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 12, 25, 9, 0);
    /** 최대 3번 요청한다. 세 번째 요청 뒤 12분이 지나면 실패로 끝낸다. */
    private static final List<Duration> WAITS =
            List.of(Duration.ofMinutes(3), Duration.ofMinutes(6), Duration.ofMinutes(12));

    @InjectMocks
    private InterviewFlowService interviewFlowService;

    @Mock private ApplicantRepository applicantRepository;
    @Mock private InterviewSessionRepository interviewSessionRepository;
    @Mock private TechnicalSkillReportRepository technicalSkillReportRepository;
    @Mock private DetailAnalysisReportRepository detailAnalysisReportRepository;
    @Mock private CultureReportRepository cultureReportRepository;
    // 순수 계산 컴포넌트라 실제 구현을 주입해 파생 값까지 검증한다.
    @Spy private CulturefitAxisService culturefitAxisService = new CulturefitAxisService();
    @Mock private DomainEventPublisher domainEventPublisher;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private InterviewQuestionVoiceService interviewQuestionVoiceService;
    @Mock private ResumeService resumeService;
    @Mock private ApplicantJobPostingService applicantJobPostingService;
    @Mock private InterviewReadinessService interviewReadinessService;
    // 실제 타이머를 SimpleMeterRegistry에 기록해 flow·outcome 태그까지 검증한다.
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    @Spy private AiRoundtripMetrics aiRoundtripMetrics = new AiRoundtripMetrics(meterRegistry);

    @Test
    @DisplayName("면접 시작 시 새 세션을 만들고 첫 질문 생성 요청 이벤트를 발행한다")
    void startInterview_CreatesSessionAndPublishesFirstQuestionRequest() {
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));

        InterviewStartResponse response = interviewFlowService.startInterview(
                APPLICANT_PUBLIC_ID,
                startRequest()
        );

        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(interviewSessionRepository).save(sessionCaptor.capture());
        InterviewSession session = sessionCaptor.getValue();

        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());

        assertThat(response.interviewSessionId()).isEqualTo(session.getInterviewSessionId());
        assertThat(response.status()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION.name());
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);
        assertThat(session.getQuestionRequestedAt()).isNotNull();
        assertThat(session.getTranscript()).isEmpty();
        assertThat(session.getQuarter()).matches("\\d{4}Q[1-4]");

        EventEnvelope<?> envelope = eventCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
        InterviewQuestionRequestedData data = (InterviewQuestionRequestedData) envelope.data();
        assertThat(data.applicantId()).isEqualTo(1L);
        assertThat(data.interviewSessionId()).isEqualTo(session.getInterviewSessionId());
        assertThat(data.sequence()).isEqualTo(1);
        assertThat(data.lastQuestionCode()).isNull();
        assertThat(data.lastInterview().question()).isNull();
        assertThat(data.lastInterview().answer()).isNull();
        assertThat(data.job()).isEqualTo("DEVELOPER");
        assertThat(data.role()).isEqualTo("BACKEND");
    }

    @Test
    @DisplayName("같은 지원자가 면접을 여러 번 시작해도 매번 다른 interview_session_id를 만든다")
    void startInterview_AllowsMultipleSessionsForSameApplicant() {
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));

        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());
        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());

        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(interviewSessionRepository, times(2)).save(sessionCaptor.capture());

        List<InterviewSession> sessions = sessionCaptor.getAllValues();
        assertThat(sessions.get(0).getInterviewSessionId()).isNotEqualTo(sessions.get(1).getInterviewSessionId());
        verify(domainEventPublisher, times(2)).publishAfterCommit(any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            true  | 지원 직군과 직무를 확인하지 못했습니다. 지원 서류를 보완한 뒤 분석을 다시 요청해 주세요.
            false | 지원 직군과 직무를 확인하지 못해 이 공고로는 면접을 진행할 수 없습니다.
            """)
    @DisplayName("직군·직무를 확인하지 못한 공고는 다시 분석할 수 있을 때만 재요청을 안내한다")
    void startInterview_GuidesRetryOnlyWhenJobRoleIsRetryable(boolean retryable, String message) {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenPostingWithResume(applicant, posting);
        given(interviewReadinessService.evaluate(posting)).willReturn(new InterviewReadiness(POSTING_PUBLIC_ID, false,
                PostingAnalysisGuidanceType.JOB_ROLE_UNRESOLVED,
                retryable ? PostingAnalysisProgressStatus.DOCUMENT_FAILED : PostingAnalysisProgressStatus.COMPLETED,
                retryable, null, null, null));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest()))
                .isInstanceOf(BusinessException.class)
                .hasMessage(message)
                .extracting("code").isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);
        verifyNoInteractions(interviewSessionRepository, domainEventPublisher);
    }

    @ParameterizedTest
    @EnumSource(PostingAnalysisGuidanceType.class)
    @DisplayName("공고 분석이 준비되지 않으면 사유마다 거절하고 세션 저장·이벤트 발행을 하지 않는다")
    void startInterview_RejectsWhenPostingAnalysisIsNotReady(PostingAnalysisGuidanceType guidance) {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenPostingWithResume(applicant, posting);
        given(interviewReadinessService.evaluate(posting)).willReturn(blocked(guidance));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest()))
                .isInstanceOf(BusinessException.class)
                .hasMessage(REJECTION_MESSAGES.get(guidance))
                .extracting("code")
                .isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);

        verifyNoInteractions(interviewSessionRepository, domainEventPublisher, messagingTemplate);
    }

    @Test
    @DisplayName("거절 안내는 사유 7종을 모두 구분한다")
    void rejectionMessages_AreDistinctForEveryGuidance() {
        assertThat(REJECTION_MESSAGES).containsOnlyKeys(PostingAnalysisGuidanceType.values());
        assertThat(REJECTION_MESSAGES.values()).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("지원자 공통 분석 리포트가 남아 있어도 공고 분석이 없으면 면접을 시작할 수 없고 공통 리포트는 읽지 않는다")
    void startInterview_IgnoresApplicantLevelAnalysis() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenPostingWithResume(applicant, posting);
        // 공통 분석 결과(job·role 있음)가 남은 상황. 읽지 않아야 하므로 lenient로 둔다.
        org.mockito.Mockito.lenient().when(technicalSkillReportRepository.findByApplicant(applicant))
                .thenReturn(Optional.of(completedAnalysis()));
        given(interviewReadinessService.evaluate(posting))
                .willReturn(blocked(PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);

        verify(interviewSessionRepository, never()).save(any());
        verifyNoInteractions(domainEventPublisher, technicalSkillReportRepository);
    }

    @Test
    @DisplayName("공고를 잠근 뒤 한 번만 판정하고, 질문 요청 하나만 발행하며 공통 기술 리포트는 읽지 않는다")
    void startInterview_JudgesLockedPostingOnceAndPublishesOnlyQuestionRequest() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenPostingWithResume(applicant, posting);
        given(interviewReadinessService.evaluate(posting)).willReturn(ready("DEVELOPER", "FRONTEND"));

        // when
        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());

        // then
        var order = org.mockito.Mockito.inOrder(applicantJobPostingService, resumeService, interviewReadinessService,
                interviewSessionRepository);
        order.verify(applicantJobPostingService).requireOwnedPostingForUpdate(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID);
        order.verify(resumeService).findApplicationResume(posting);
        order.verify(interviewReadinessService).evaluate(posting);
        order.verify(interviewSessionRepository).save(any());
        org.mockito.Mockito.verifyNoMoreInteractions(applicantJobPostingService, resumeService, interviewReadinessService);

        InterviewQuestionRequestedData data = onlyQuestionRequest();
        assertThat(data.postingPublicId()).isEqualTo(POSTING_PUBLIC_ID);
        assertThat(data.job()).isEqualTo("DEVELOPER");
        assertThat(data.role()).isEqualTo("FRONTEND");
        verifyNoInteractions(technicalSkillReportRepository);
    }

    @Test
    @DisplayName("이전 면접 결과를 제출한 직후에도 같은 지원자는 새 면접을 바로 시작할 수 있다")
    void startInterview_AllowsRightAfterSubmittingPreviousInterview() {
        // given: 같은 지원자의 종료된 세션을 방금 제출했다
        Applicant applicant = applicant();
        UUID submittedSessionId = UUID.randomUUID();
        InterviewSession submitted = session(submittedSessionId, applicant, InterviewSessionStatus.FINISHED,
                List.of(new InterviewTurnDTO("E_00_00", 1, "면접이 종료되었습니다.", null)));
        given(interviewSessionRepository.findByInterviewSessionId(submittedSessionId)).willReturn(Optional.of(submitted));
        interviewFlowService.requestAnalysis(submittedSessionId, APPLICANT_PUBLIC_ID);

        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));

        // when
        InterviewStartResponse response = interviewFlowService.startInterview(
                APPLICANT_PUBLIC_ID,
                startRequest()
        );

        // then
        assertThat(submitted.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        assertThat(response.status()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION.name());
        verify(interviewSessionRepository).save(any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "not-a-uuid", "0f8fad5b-d9cb-469f-a165-70867728950", "0f8fad5bd9cb469fa16570867728950e"})
    @DisplayName("V2: posting_public_id가 없거나 공백이거나 UUID 형식이 아니면 VALIDATION_FAILED이고 조회·저장·발행이 없다")
    void startInterview_RejectsInvalidPostingPublicId(String postingPublicId) {
        // when & then
        assertThatThrownBy(() -> interviewFlowService.startInterview(
                APPLICANT_PUBLIC_ID, new InterviewStartRequest("TECHNICAL", postingPublicId)))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.VALIDATION_FAILED);

        verifyNoInteractions(applicantRepository, applicantJobPostingService, resumeService, interviewReadinessService,
                interviewSessionRepository, domainEventPublisher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"JOB_POSTING_NOT_FOUND", "RESUME_NOT_FOUND"})
    @DisplayName("V2: 타인·미존재 공고(JOB_POSTING_NOT_FOUND)나 이력서 없는 공고(RESUME_NOT_FOUND)면 세션 저장·이벤트 발행 없이 그 오류를 던진다")
    void startInterview_RejectsWhenPostingOrResumeMissing(String errorCode) {
        // given
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        var lockedPosting = given(applicantJobPostingService.requireOwnedPostingForUpdate(
                APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID));
        if (errorCode.equals("JOB_POSTING_NOT_FOUND")) {
            lockedPosting.willThrow(new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
        } else {
            ApplicantJobPosting posting = posting(applicant);
            lockedPosting.willReturn(posting);
            given(resumeService.findApplicationResume(posting)).willReturn(Optional.empty());
        }

        // when & then
        assertThatThrownBy(() -> interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.valueOf(errorCode));

        verifyNoInteractions(interviewReadinessService, interviewSessionRepository, domainEventPublisher);
    }

    @Test
    @DisplayName("V2: 시작에 성공하면 세션의 jobPosting이 잠근 공고이고 기존과 같은 질문 요청을 발행한다")
    void startInterview_SetsLockedJobPosting() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting);

        // when
        InterviewStartResponse response = interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());

        // then
        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(interviewSessionRepository).save(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().getJobPosting()).isSameAs(posting);
        assertThat(response.interviewSessionId()).isEqualTo(sessionCaptor.getValue().getInterviewSessionId());
        assertThat(response.status()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION.name());
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());
        assertThat(eventCaptor.getValue().eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
    }

    @Test
    @DisplayName("질문 요청은 세션의 공고 공개 ID를 포함하고 서류는 포함하지 않는다")
    void questionRequestedPayload_IncludesOnlyPostingPublicId() {
        // given
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));

        // when
        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());

        // then
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());
        JsonNode payload = new ObjectMapper().valueToTree(eventCaptor.getValue().data());
        Set<String> fields = new java.util.TreeSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "applicant_id", "applicant_name", "posting_public_id", "interview_session_id", "last_question_code",
                "sequence", "job", "role", "last_interview");
        assertThat(payload.path("applicant_id").asLong()).isEqualTo(1L);
        assertThat(payload.path("interview_session_id").isNull()).isFalse();
        assertThat(payload.get("posting_public_id").asText()).isEqualTo(POSTING_PUBLIC_ID);
    }

    @Test
    @DisplayName("답변 제출 시 기존 질문 turn을 overwrite하고 다음 질문 요청 이벤트를 발행한다")
    void submitAnswer_UpdatesTurnAndPublishesNextQuestionRequest() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        ApplicantJobPosting posting = posting(applicant);
        InterviewSession session = session(sessionId, applicant, posting, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewReadinessService.evaluate(posting)).willReturn(ready("DEVELOPER", "BACKEND"));

        interviewFlowService.submitAnswer(
                sessionId,
                APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "첫 답변")
        );

        assertThat(session.getTranscript()).hasSize(1);
        assertThat(session.getTranscript().get(0).answer()).isEqualTo("첫 답변");
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);
        assertThat(session.getQuestionRequestedAt()).isNotNull();

        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());

        EventEnvelope<?> envelope = eventCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
        InterviewQuestionRequestedData data = (InterviewQuestionRequestedData) envelope.data();
        assertThat(data.postingPublicId()).isEqualTo(POSTING_PUBLIC_ID);
        assertThat(data.job()).isEqualTo("DEVELOPER");
        assertThat(data.role()).isEqualTo("BACKEND");
        verifyNoInteractions(technicalSkillReportRepository, applicantJobPostingService);
        assertThat(data.sequence()).isEqualTo(2);
        assertThat(data.lastQuestionCode()).isEqualTo("S_01_00");
        assertThat(data.lastInterview().question()).isEqualTo("첫 질문");
        assertThat(data.lastInterview().answer()).isEqualTo("첫 답변");
    }

    @Test
    @DisplayName("첫 질문과 후속 질문은 세션 공고의 같은 job·role·posting_public_id를 쓴다")
    void questionRequests_KeepPostingJobAndRoleThroughoutSession() {
        // given
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));
        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());
        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(interviewSessionRepository).save(sessionCaptor.capture());
        InterviewSession session = sessionCaptor.getValue();
        UUID sessionId = session.getInterviewSessionId();
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        for (int sequence = 1; sequence <= 2; sequence++) {
            String code = "S_0" + sequence + "_00";
            interviewFlowService.handleQuestionGenerated(
                    new InterviewQuestionGeneratedData(1L, sessionId, code, sequence, "질문 " + sequence));
            interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                    new InterviewAnswerSubmitRequest(code, sequence, "답변 " + sequence));
        }

        // then
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher, times(3)).publishAfterCommit(eventCaptor.capture());
        assertThat(eventCaptor.getAllValues()).allSatisfy(envelope -> {
            assertThat(envelope.eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
            InterviewQuestionRequestedData data = (InterviewQuestionRequestedData) envelope.data();
            assertThat(data.postingPublicId()).isEqualTo(POSTING_PUBLIC_ID);
            assertThat(data.job()).isEqualTo("DEVELOPER");
            assertThat(data.role()).isEqualTo("BACKEND");
        });
        verifyNoInteractions(technicalSkillReportRepository);
    }

    @Test
    @DisplayName("공고가 없는 과거 세션의 후속 질문은 공통 리포트로 메우지 않고 거절한다")
    void submitAnswer_RejectsSessionWithoutPosting() {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "첫 답변")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("지원 공고가 연결되지 않은 면접은 이어서 진행할 수 없습니다. 공고를 선택해 새 면접을 시작해 주세요.")
                .extracting("code")
                .isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);

        verifyNoInteractions(domainEventPublisher, technicalSkillReportRepository, interviewReadinessService);
    }

    @Test
    @DisplayName("인정된 서류 분석 성공이 없는 세션의 후속 질문은 공통 리포트로 메우지 않고 거절한다")
    void submitAnswer_RejectsWhenPostingHasNoAcceptedAnalysis() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, posting, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewReadinessService.evaluate(posting))
                .willReturn(blocked(PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "첫 답변")))
                .isInstanceOf(BusinessException.class)
                .hasMessage(REJECTION_MESSAGES.get(PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED))
                .extracting("code")
                .isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);

        verifyNoInteractions(domainEventPublisher, technicalSkillReportRepository);
    }

    @Test
    @DisplayName("다음 질문 대기 중 재제출은 공고가 없는 과거 세션도 INTERVIEW_QUESTION_NOT_READY로 거절한다")
    void submitAnswer_RejectsResubmissionWithoutPosting() {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "수정 답변")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_QUESTION_NOT_READY);
        assertThat(session.getTranscript().get(0).answer()).isEqualTo("첫 답변");
        verifyNoInteractions(domainEventPublisher, interviewReadinessService);
    }

    @Test
    @DisplayName("다음 질문 대기 중 재제출은 공고 분석이 없어도 INTERVIEW_QUESTION_NOT_READY로 거절한다")
    void submitAnswer_RejectsResubmissionWhenPostingHasNoAcceptedAnalysis() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, posting, InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "수정 답변")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_QUESTION_NOT_READY);
        assertThat(session.getTranscript().get(0).answer()).isEqualTo("첫 답변");
        verifyNoInteractions(domainEventPublisher, interviewReadinessService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"첫 답변", "수정 답변"})
    @DisplayName("다음 질문 대기 중 재제출은 같은 답변이든 고친 답변이든 거절하고 답변과 질문 요청 시각을 바꾸지 않는다")
    void submitAnswer_RejectsWhileWaitingForQuestion(String resubmitted) {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        LocalDateTime requestedAt = LocalDateTime.now().minusSeconds(30);
        InterviewTurnDTO answered = new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변");
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .jobPosting(posting(applicant))
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.WAITING_FOR_QUESTION)
                .transcript(List.of(answered))
                .questionRequestedAt(requestedAt)
                .build();
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, resubmitted)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_QUESTION_NOT_READY);
        assertThat(session.getTranscript()).containsExactly(answered);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);
        assertThat(session.getQuestionRequestedAt()).isEqualTo(requestedAt);
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("다음 질문이 온 뒤에도 이미 답변한 이전 질문의 답변은 바꿀 수 없다")
    void submitAnswer_RejectsAlreadyAnsweredTurn() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewTurnDTO answered = new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변");
        InterviewTurnDTO current = InterviewTurnDTO.questionOnly("S_02_00", 2, "둘째 질문");
        InterviewSession session = session(sessionId, applicant, posting(applicant),
                InterviewSessionStatus.QUESTION_READY, List.of(answered, current));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 1, "수정 답변")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("이미 답변한 질문입니다.")
                .extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThat(session.getTranscript()).containsExactly(answered, current);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("답변 제출 대상은 questionCode와 sequence가 모두 일치해야 한다")
    void submitAnswer_RequiresExactQuestionCodeAndSequenceMatch() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.submitAnswer(
                sessionId,
                APPLICANT_PUBLIC_ID,
                new InterviewAnswerSubmitRequest("S_01_00", 2, "잘못된 답변")
        ))
                .isInstanceOf(BusinessException.class)
                .hasMessage("답변 대상 질문을 찾을 수 없습니다.");

        assertThat(session.getTranscript().get(0).answer()).isNull();
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("답변 사전 검증: 질문 대기 상태의 미답변 질문이고 공고 분석이 인정됐으면 통과한다")
    void validateAnswerTarget_PassesForUnansweredQuestionInReadyState() {
        UUID sessionId = UUID.randomUUID();
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        InterviewSession session = session(sessionId, applicant, posting, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewReadinessService.evaluate(posting)).willReturn(ready("DEVELOPER", "BACKEND"));

        assertThatNoException().isThrownBy(() ->
                interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1));
    }

    @Test
    @DisplayName("답변 사전 검증: 다른 지원자의 세션이면 FORBIDDEN 예외가 발생한다")
    void validateAnswerTarget_RejectsOtherApplicantsSession() {
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, "other-public-id", "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    @DisplayName("답변 사전 검증: 종료·제출된 세션이면 INTERVIEW_ALREADY_COMPLETED 예외가 발생한다")
    void validateAnswerTarget_RejectsClosedSession() {
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.FINISHED,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_ALREADY_COMPLETED);
    }

    @Test
    @DisplayName("답변 사전 검증: 질문 대기 상태가 아니면(이미 답변해 다음 질문 대기 중) INTERVIEW_QUESTION_NOT_READY 예외가 발생한다")
    void validateAnswerTarget_RejectsWhenNotQuestionReady() {
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_QUESTION_NOT_READY);
    }

    @Test
    @DisplayName("답변 사전 검증: 대상 질문(코드·sequence)이 없거나 이미 답변한 질문이면 BAD_REQUEST 예외가 발생한다")
    void validateAnswerTarget_RejectsMissingOrAnsweredTurn() {
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.QUESTION_READY,
                List.of(
                        new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변"),
                        InterviewTurnDTO.questionOnly("S_02_00", 2, "둘째 질문")
                ));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_02_00", 9))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    @DisplayName("답변 사전 검증: 공고가 없는 과거 세션이면 답변 제출과 같은 오류로 거절한다")
    void validateAnswerTarget_RejectsSessionWithoutPosting() {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .hasMessage("지원 공고가 연결되지 않은 면접은 이어서 진행할 수 없습니다. 공고를 선택해 새 면접을 시작해 주세요.")
                .extracting("code").isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);
    }

    @Test
    @DisplayName("답변 사전 검증: 공고에 인정된 서류 분석 성공이 없으면 답변 제출과 같은 오류로 거절한다")
    void validateAnswerTarget_RejectsWhenPostingHasNoAcceptedAnalysis() {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = posting(applicant);
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, posting, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewReadinessService.evaluate(posting))
                .willReturn(blocked(PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.validateAnswerTarget(sessionId, APPLICANT_PUBLIC_ID, "S_01_00", 1))
                .isInstanceOf(BusinessException.class)
                .hasMessage(REJECTION_MESSAGES.get(PostingAnalysisGuidanceType.DOCUMENT_ANALYSIS_FAILED))
                .extracting("code").isEqualTo(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED);
    }

    @Test
    @DisplayName("이미 저장된 질문 생성 이벤트가 중복 수신되면 transcript에 다시 append하지 않는다")
    void handleQuestionGenerated_IgnoresDuplicateQuestion() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.QUESTION_READY,
                List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")));

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L,
                sessionId,
                "S_01_00",
                1,
                "첫 질문"
        ));

        assertThat(session.getTranscript()).hasSize(1);
        verifyNoInteractions(domainEventPublisher);
        verifyNoInteractions(interviewQuestionVoiceService);
    }

    @ParameterizedTest(name = "[{index}] status={0}")
    @EnumSource(value = InterviewSessionStatus.class, names = {"QUESTION_READY", "FINISHED", "FAILED"})
    @DisplayName("질문을 기다리지 않는 세션에 늦게 온 질문은 순번이 맞아도 무시한다")
    void handleQuestionGenerated_IgnoresReplyWhenNotWaiting(InterviewSessionStatus status) {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewTurnDTO turn = new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변");
        InterviewSession session = session(sessionId, applicant(), status, List.of(turn));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleQuestionGenerated(
                new InterviewQuestionGeneratedData(1L, sessionId, "S_02_00", 2, "늦은 질문"));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(status);
        assertThat(session.getTranscript()).containsExactly(turn);
        verifyNoInteractions(interviewQuestionVoiceService, messagingTemplate);
    }

    @ParameterizedTest(name = "[{index}] sequence={0}")
    @ValueSource(ints = {1, 3})
    @DisplayName("다음 질문을 기다리는 중에도 순번이 다른 질문은 무시한다")
    void handleQuestionGenerated_IgnoresUnexpectedSequence(int sequence) {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewTurnDTO turn = new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변");
        InterviewSession session = session(sessionId, applicant(), InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(turn));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleQuestionGenerated(
                new InterviewQuestionGeneratedData(1L, sessionId, "S_09_00", sequence, "다른 질문"));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);
        assertThat(session.getTranscript()).containsExactly(turn);
        verifyNoInteractions(interviewQuestionVoiceService, messagingTemplate);
    }

    @Test
    @DisplayName("새 질문이 생성되면 transcript에 append하고 QUESTION_READY 상태로 바꾼 뒤 TTS 작업을 위임한다")
    void handleQuestionGenerated_AppendsQuestionAndDispatchesVoice() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L,
                sessionId,
                "S_02_00",
                2,
                "Kafka를 선택한 이유가 무엇인가요?"
        ));

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
        assertThat(session.getTranscript()).hasSize(2);

        ArgumentCaptor<InterviewQuestionVoiceService.QuestionVoiceCommand> commandCaptor =
                ArgumentCaptor.forClass(InterviewQuestionVoiceService.QuestionVoiceCommand.class);
        verify(interviewQuestionVoiceService).dispatch(commandCaptor.capture());

        InterviewQuestionVoiceService.QuestionVoiceCommand command = commandCaptor.getValue();
        assertThat(command.interviewSessionId()).isEqualTo(sessionId);
        assertThat(command.applicantPublicId()).isEqualTo(APPLICANT_PUBLIC_ID);
        assertThat(command.questionCode()).isEqualTo("S_02_00");
        assertThat(command.sequence()).isEqualTo(2);
        assertThat(command.question()).isEqualTo("Kafka를 선택한 이유가 무엇인가요?");

        // QUESTION_READY는 TTS 서비스가 푸시하므로 여기서 직접 보내지 않는다.
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    @DisplayName("E_ 질문이 생성되면 면접을 종료 상태로만 두고 분석 요청은 발행하지 않는다")
    void handleQuestionGenerated_StopsAtFinishedForEndQuestion() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(
                        new InterviewTurnDTO("S_01_00", 1, "기술 질문", "기술 답변"),
                        new InterviewTurnDTO("C_01_00", 2, "컬처 질문", "컬처 답변")
                ));

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L,
                sessionId,
                "E_00_00",
                3,
                "면접이 종료되었습니다."
        ));

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FINISHED);
        assertThat(session.getTranscript()).hasSize(3);
        verifyNoInteractions(domainEventPublisher);
        verifyNoInteractions(interviewQuestionVoiceService);

        ArgumentCaptor<InterviewWebSocketMessageResponse> messageCaptor =
                ArgumentCaptor.forClass(InterviewWebSocketMessageResponse.class);
        verify(messagingTemplate).convertAndSendToUser(
                eq(APPLICANT_PUBLIC_ID),
                eq("/queue/interviews"),
                messageCaptor.capture()
        );

        InterviewWebSocketMessageResponse message = messageCaptor.getValue();
        assertThat(message.type()).isEqualTo("INTERVIEW_FINISHED");
        assertThat(message.status()).isEqualTo(InterviewSessionStatus.FINISHED.name());
        assertThat(message.interviewSessionId()).isEqualTo(sessionId);
    }

    @Test
    @DisplayName("구직자가 분석을 요청하면 transcript 저장 요청 이벤트를 발행하고 세션 ID와 상태만 돌려준다")
    void requestAnalysis_PublishesTranscriptSaveRequest() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.FINISHED,
                List.of(
                        new InterviewTurnDTO("S_01_00", 1, "기술 질문", "기술 답변"),
                        new InterviewTurnDTO("C_01_00", 2, "컬처 질문", "컬처 답변"),
                        new InterviewTurnDTO("E_00_00", 3, "면접이 종료되었습니다.", null)
                ));

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        LocalDateTime before = LocalDateTime.now();
        InterviewAnalysisSubmitResponse response = interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID);

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        assertThat(session.getTranscriptSaveRequestedAt()).isAfterOrEqualTo(before);
        assertThat(response.interviewSessionId()).isEqualTo(sessionId);
        assertThat(response.status()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED.name());

        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());

        EventEnvelope<?> envelope = eventCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED);
        InterviewTranscriptSaveRequestedData data = (InterviewTranscriptSaveRequestedData) envelope.data();
        assertThat(data.interviewSessionId()).isEqualTo(sessionId);
        assertThat(data.skillInterview().turns()).hasSize(1);
        assertThat(data.skillInterview().turns().get(0).answer()).isEqualTo("기술 답변");
        assertThat(data.cultureInterview().turns()).hasSize(1);
        assertThat(data.cultureInterview().turns().get(0).question()).isEqualTo("컬처 질문");
    }

    @Test
    @DisplayName("면접이 종료되지 않았으면 분석을 요청할 수 없다")
    void requestAnalysis_RejectsWhenInterviewIsNotFinished() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.QUESTION_READY, List.of());

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_NOT_FINISHED);

        verifyNoInteractions(domainEventPublisher);
    }

    @ParameterizedTest(name = "[{index}] status={0}")
    @EnumSource(value = InterviewSessionStatus.class,
            names = {"TRANSCRIPT_SAVE_REQUESTED", "TRANSCRIPT_SAVED", "REPORT_REQUESTED", "REPORT_COMPLETED"})
    @DisplayName("이미 분석을 요청한 면접은 다시 요청할 수 없다")
    void requestAnalysis_RejectsWhenAnalysisAlreadyRequested(InterviewSessionStatus status) {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, status, List.of());

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_ANALYSIS_ALREADY_REQUESTED);

        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("제출하기 전에 실패한 면접은 제출할 수 없고 새 면접을 안내한다")
    void requestAnalysis_RejectsSessionFailedBeforeSubmission() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.FAILED, List.of());

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessage("질문을 받지 못해 끝난 면접입니다. 새 면접을 시작해 주세요.")
                .extracting("code")
                .isEqualTo(ErrorCode.INTERVIEW_NOT_SUBMITTABLE);

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FAILED);
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("제출한 적이 있는 실패 면접은 다시 제출할 수 있고 스크립트 저장부터 다시 요청한다")
    void requestAnalysis_AllowsFailedSessionSubmittedBefore() {
        // given
        UUID sessionId = UUID.randomUUID();
        LocalDateTime firstSubmittedAt = LocalDateTime.now().minusHours(1);
        InterviewSession session = failedSession(sessionId, firstSubmittedAt, null);
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        InterviewAnalysisSubmitResponse response = interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID);

        // then
        assertThat(response.status()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED.name());
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        assertThat(session.getTranscriptSaveRequestedAt()).isAfter(firstSubmittedAt);
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());
        assertThat(eventCaptor.getValue().eventType()).isEqualTo(EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED);
    }

    @Test
    @DisplayName("다른 지원자의 면접 세션에는 분석을 요청할 수 없다")
    void requestAnalysis_RejectsOtherApplicantsSession() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.FINISHED, List.of());

        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.requestAnalysis(sessionId, "other-public-id"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN);

        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("transcript 저장 완료 이벤트 수신 시 report 요청 이벤트를 이어서 발행한다")
    void handleTranscriptSaved_PublishesReportRequest() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED, List.of());

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, true));

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        assertThat(session.getReportRequestedAt()).isNotNull();

        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());

        EventEnvelope<?> envelope = eventCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo(EventType.INTERVIEW_REPORT_REQUESTED);
        JsonNode payload = new ObjectMapper().valueToTree(envelope.data());
        assertThat(payload.get("posting_public_id").isNull()).isTrue();
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    @DisplayName("리포트 요청은 세션에 저장된 공고의 posting_public_id를 담고 공고 분석을 다시 판정하지 않는다")
    void handleTranscriptSaved_ReportRequestCarriesSessionPosting() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, posting(applicant),
                InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED, List.of());
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, true));

        // then
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());
        JsonNode payload = new ObjectMapper().valueToTree(eventCaptor.getValue().data());
        assertThat(payload.get("posting_public_id").asText()).isEqualTo(POSTING_PUBLIC_ID);
        verifyNoInteractions(interviewReadinessService, technicalSkillReportRepository);
    }

    @Test
    @DisplayName("transcript 저장 완료 이벤트는 transcript 저장 요청 상태에서만 처리한다")
    void handleTranscriptSaved_RejectsOutOfOrderEvent() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.QUESTION_READY, List.of());

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.handleTranscriptSaved(
                new InterviewTranscriptSavedData(1L, sessionId, true)
        ))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("interview transcript saved event is out of order");

        verifyNoInteractions(domainEventPublisher);
    }

    @ParameterizedTest(name = "[{index}] saved={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("실패한 면접에 늦게 온 스크립트 저장 회신은 성공과 실패 모두 무시한다")
    void handleTranscriptSaved_IgnoresFailedSession(boolean saved) {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = failedSession(sessionId, LocalDateTime.now().minusHours(1), null);
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, saved));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FAILED);
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("최종 평가 수신 시 evaluation과 컬처핏(10개 가치·좌표·파생 4축)을 리포트에 insert한다")
    void handleReportCompleted_InsertsDetailAnalysisReport() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.REPORT_REQUESTED, List.of());
        Map<String, Object> evaluation = validEvaluation();

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId,
                evaluation,
                new CultureAxisData(0.1234, -0.0567)
        ));

        ArgumentCaptor<DetailAnalysisReport> reportCaptor = ArgumentCaptor.forClass(DetailAnalysisReport.class);
        verify(detailAnalysisReportRepository).save(reportCaptor.capture());

        DetailAnalysisReport saved = reportCaptor.getValue();
        assertThat(saved.getApplicant()).isEqualTo(applicant);
        assertThat(saved.getInterviewSession()).isEqualTo(session);
        assertThat(saved.getSkillAnalysis())
                .containsEntry("evaluation_version", "2026-11-12.1-evidence-boundaries-luna")
                .containsEntry("overall_score", null)
                .containsKey("criteria_summary");
        assertThat(saved.getSkillTags()).containsExactly("Spring", "Java");

        assertThat(saved.getCultureAnalysis()).containsEntry("extracted_culturefit", EXTRACTED_CULTUREFIT);
        assertThat(asMap(saved.getCultureAnalysis().get("culture_axis")))
                .containsEntry("x_axis", 0.1234)
                .containsEntry("y_axis", -0.0567);

        // 파생 4축 점수는 축에 속한 가치 원점수의 평균이다(쾌락은 성과·영향에 포함, AI와 같음).
        Map<String, Object> axisScores = asMap(saved.getCultureAnalysis().get("culture_axis_scores"));
        assertThat(((Number) axisScores.get("openness_to_change")).doubleValue())
                .isCloseTo((0.72 + 0.55) / 2, within(1e-9));
        assertThat(((Number) axisScores.get("self_enhancement")).doubleValue())
                .isCloseTo((0.84 + 0.22 + 0.31) / 3, within(1e-9));
        assertThat(((Number) axisScores.get("conservation")).doubleValue())
                .isCloseTo((0.61 + 0.48 + 0.35) / 3, within(1e-9));
        assertThat(((Number) axisScores.get("self_transcendence")).doubleValue())
                .isCloseTo((0.76 + 0.69) / 2, within(1e-9));

        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    @DisplayName("최종 평가 재수신 시 같은 면접 세션의 리포트를 갱신하고 스킬 태그·컬처핏 스타일을 반영한다")
    void handleReportCompleted_UpdatesExistingReportAndApplicantAnalysis() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.REPORT_COMPLETED, List.of());
        DetailAnalysisReport existing = DetailAnalysisReport.builder()
                .applicant(applicant)
                .interviewSession(session)
                .skillAnalysis(Map.of())
                .cultureAnalysis(Map.of())
                .skillTags(List.of("Python"))
                .build();
        TechnicalSkillReport technicalSkillReport = TechnicalSkillReport.builder()
                .applicant(applicant)
                .job("DEVELOPER")
                .role("BACKEND")
                .skillTags(List.of("Python"))
                .build();
        CultureReport cultureReport = CultureReport.builder()
                .applicant(applicant)
                .culturefitStyles(CulturefitStyle.STEADY_SUPPORTER)
                .culturefitTag(List.of("주도성"))
                .build();
        Map<String, Object> evaluation = validEvaluation();
        evaluation.put("evaluation_version", "updated-version");

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.of(existing));
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.of(technicalSkillReport));
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.of(cultureReport));

        interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId,
                evaluation,
                new CultureAxisData(0.1234, -0.0567)
        ));

        verify(detailAnalysisReportRepository, never()).save(any());
        assertThat(existing.getSkillAnalysis()).containsEntry("evaluation_version", "updated-version");
        assertThat(existing.getCultureAnalysis()).containsKeys("extracted_culturefit", "culture_axis", "culture_axis_scores");
        assertThat(existing.getSkillTags()).containsExactly("Spring", "Java");

        // skill_tags · user_provided_tags는 기술 리포트에 반영한다(job/role은 유지).
        assertThat(technicalSkillReport.getSkillTags()).containsExactly("Spring", "Java");
        assertThat(technicalSkillReport.getApplicationProviderTags()).containsExactly("Java");
        assertThat(technicalSkillReport.getJob()).isEqualTo("DEVELOPER");

        // x ≥ 0(자율·혁신) · y < 0(관계·공동체) 사분면 → 포용적 혁신가. 컬처핏 태그는 유지한다.
        assertThat(cultureReport.getCulturefitStyles()).isEqualTo(CulturefitStyle.INCLUSIVE_INNOVATOR);
        assertThat(cultureReport.getCulturefitTag()).containsExactly("주도성");
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    @DisplayName("공통 분석이 없던 구직자도 면접 스킬 태그를 저장하고 job·role은 비워 둔다")
    void handleReportCompleted_SavesSkillTagsWhenTechnicalReportMissing() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = givenReportRequestedWithoutTechnicalReport(applicant);

        // when
        interviewFlowService.handleReportCompleted(
                reportCompleted(sessionId, validEvaluation(), new CultureAxisData(0.1, 0.1)));

        // then
        ArgumentCaptor<TechnicalSkillReport> captor = ArgumentCaptor.forClass(TechnicalSkillReport.class);
        verify(technicalSkillReportRepository).save(captor.capture());
        TechnicalSkillReport saved = captor.getValue();
        assertThat(saved.getApplicant()).isSameAs(applicant);
        assertThat(saved.getSkillTags()).containsExactly("Spring", "Java");
        assertThat(saved.getApplicationProviderTags()).containsExactly("Java");
        assertThat(saved.getJob()).isNull();
        assertThat(saved.getRole()).isNull();
    }

    @Test
    @DisplayName("기술 리포트가 없을 때 비어 있는 태그 목록은 저장 값에 넣지 않는다")
    void handleReportCompleted_IgnoresEmptyTagListWhenTechnicalReportMissing() {
        // given
        UUID sessionId = givenReportRequestedWithoutTechnicalReport(applicant());

        // when
        interviewFlowService.handleReportCompleted(new InterviewReportCompletedData(1L, sessionId, "홍길동",
                List.of("Spring"), List.of(), validEvaluation(), EXTRACTED_CULTUREFIT, null));

        // then
        ArgumentCaptor<TechnicalSkillReport> captor = ArgumentCaptor.forClass(TechnicalSkillReport.class);
        verify(technicalSkillReportRepository).save(captor.capture());
        assertThat(captor.getValue().getSkillTags()).containsExactly("Spring");
        assertThat(captor.getValue().getApplicationProviderTags()).isNull();
    }

    @ParameterizedTest
    @NullSource
    @MethodSource("emptyTags")
    @DisplayName("기술 리포트가 없고 두 태그 목록이 모두 비면 행을 만들지 않는다")
    void handleReportCompleted_DoesNotCreateTechnicalReportWithoutTags(List<String> tags) {
        // given
        UUID sessionId = givenReportRequestedWithoutTechnicalReport(applicant());

        // when
        interviewFlowService.handleReportCompleted(new InterviewReportCompletedData(1L, sessionId, "홍길동",
                tags, tags, validEvaluation(), EXTRACTED_CULTUREFIT, null));

        // then
        verify(technicalSkillReportRepository, never()).save(any());
    }

    @ParameterizedTest
    @NullSource
    @MethodSource("emptyTags")
    @DisplayName("#281: 평가 결과의 태그가 null이거나 비어 있으면 새 리포트에 빈 목록으로 저장한다")
    void handleReportCompleted_SavesEmptySkillTagsOnNewReport(List<String> tags) {
        // given
        UUID sessionId = givenReportRequestedWithoutTechnicalReport(applicant());

        // when
        interviewFlowService.handleReportCompleted(new InterviewReportCompletedData(1L, sessionId, "홍길동",
                tags, List.of("Java"), validEvaluation(), EXTRACTED_CULTUREFIT, null));

        // then: user_provided_tags로 대신 채우지 않는다
        ArgumentCaptor<DetailAnalysisReport> captor = ArgumentCaptor.forClass(DetailAnalysisReport.class);
        verify(detailAnalysisReportRepository).save(captor.capture());
        assertThat(captor.getValue().getSkillTags()).isNotNull().isEmpty();
    }

    private static Stream<List<String>> emptyTags() {
        return Stream.of(List.of());
    }

    /** 리포트 회신을 기다리는 세션. 지원자 단위 리포트는 아직 없다. */
    private UUID givenReportRequestedWithoutTechnicalReport(Applicant applicant) {
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.REPORT_REQUESTED, List.of());
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        return sessionId;
    }

    @Test
    @DisplayName("AI가 컬처핏 좌표를 보내지 않으면 10개 가치 점수를 정규화해 좌표를 계산한다")
    void handleReportCompleted_DerivesCultureAxisWhenMissing() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.REPORT_REQUESTED, List.of());

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId,
                validEvaluation(),
                null
        ));

        ArgumentCaptor<DetailAnalysisReport> reportCaptor = ArgumentCaptor.forClass(DetailAnalysisReport.class);
        verify(detailAnalysisReportRepository).save(reportCaptor.capture());

        // 정규화(평균 차감) 후 x = 자율·혁신 - 안정·질서, y = 성과·영향 - 관계·공동체 (쾌락은 성과·영향, AI와 같음)
        double mean = EXTRACTED_CULTUREFIT.values().stream().mapToDouble(Double::doubleValue).sum() / 10;
        double openness = (0.72 + 0.55) / 2 - mean;
        double enhancement = (0.84 + 0.22 + 0.31) / 3 - mean;
        double conservation = (0.61 + 0.48 + 0.35) / 3 - mean;
        double transcendence = (0.76 + 0.69) / 2 - mean;

        Map<String, Object> axis = asMap(reportCaptor.getValue().getCultureAnalysis().get("culture_axis"));
        assertThat(((Number) axis.get("x_axis")).doubleValue()).isCloseTo(openness - conservation, within(1e-9));
        assertThat(((Number) axis.get("y_axis")).doubleValue()).isCloseTo(enhancement - transcendence, within(1e-9));
    }

    @Test
    @DisplayName("report 완료 이벤트는 report 요청 이후 상태에서만 처리한다")
    void handleReportCompleted_RejectsOutOfOrderEvent() {
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED, List.of());

        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId,
                validEvaluation(),
                new CultureAxisData(0.1, 0.1)
        )))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("interview report completed event is out of order");

        verifyNoInteractions(detailAnalysisReportRepository);
    }

    @Test
    @DisplayName("리포트를 요청한 뒤 실패한 면접에 늦게 온 리포트는 저장하고 완료로 바꾸며 지연은 기록하지 않는다")
    void handleReportCompleted_AcceptsLateReportAfterFailure() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = failedSession(
                sessionId, LocalDateTime.now().minusHours(2), LocalDateTime.now().minusHours(1));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        // when
        interviewFlowService.handleReportCompleted(
                reportCompleted(sessionId, validEvaluation(), new CultureAxisData(0.1, 0.1)));

        // then
        verify(detailAnalysisReportRepository).save(any(DetailAnalysisReport.class));
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
    }

    @Test
    @DisplayName("리포트를 요청한 적이 없는 실패 면접의 리포트는 순서 오류로 거절한다")
    void handleReportCompleted_RejectsFailedSessionWithoutReportRequest() {
        // given
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = failedSession(sessionId, LocalDateTime.now().minusHours(1), null);
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(
                reportCompleted(sessionId, validEvaluation(), new CultureAxisData(0.1, 0.1))))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("interview report completed event is out of order");
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FAILED);
        verifyNoInteractions(detailAnalysisReportRepository);
    }

    @Test
    @DisplayName("지원자가 없어도 없는 세션은 INTERVIEW_SESSION_NOT_FOUND, applicant_id 불일치는 재처리 불가로 구분한다")
    void handleReportCompleted_KeepsErrorDistinctionWhenApplicantIsMissing() {
        // given: applicant_id 1은 없는 지원자다. 두 번째 세션은 다른 지원자의 것이다.
        UUID missing = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        Applicant other = Applicant.builder().applicantId(2L).publicId("other-public-id").build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(missing)).willReturn(Optional.empty());
        given(interviewSessionRepository.findWithLockByInterviewSessionId(foreign)).willReturn(Optional.of(
                session(foreign, other, InterviewSessionStatus.REPORT_REQUESTED, List.of())));

        // when & then
        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(
                reportCompleted(missing, validEvaluation(), new CultureAxisData(0.1, 0.1))))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(
                reportCompleted(foreign, validEvaluation(), new CultureAxisData(0.1, 0.1))))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("applicant_id does not match interview_session_id");
        verifyNoInteractions(detailAnalysisReportRepository, technicalSkillReportRepository, cultureReportRepository);
    }

    @ParameterizedTest(name = "[{index}] status={0}")
    @NullSource
    @ValueSource(strings = {"partial", "failed"})
    @DisplayName("#251: evaluation.status가 complete가 아니거나 없으면 저장하지 않고 재처리 불가 예외로 거절한다")
    void handleReportCompleted_RejectsIncompleteEvaluation(String status) {
        // given: AI status는 complete / partial / failed 중 하나다
        Map<String, Object> evaluation = validEvaluation();
        evaluation.put("status", status);

        // when & then
        assertRejected(UUID.randomUUID(), evaluation, "evaluation.status must be complete");
    }

    @Test
    @DisplayName("#251: criteria_summary가 없거나 Map이 아니면 거절한다")
    void handleReportCompleted_RejectsMissingCriteriaSummary() {
        // given
        Map<String, Object> missing = validEvaluation();
        missing.remove("criteria_summary");
        Map<String, Object> notMap = validEvaluation();
        notMap.put("criteria_summary", List.of("logic"));

        // when & then
        assertRejected(UUID.randomUUID(), missing, "evaluation.criteria_summary is required");
        assertRejected(UUID.randomUUID(), notMap, "evaluation.criteria_summary is required");
    }

    @ParameterizedTest(name = "[{index}] criterion={0}")
    @MethodSource("assessmentCriteriaKeys")
    @DisplayName("#251: 7개 기준 중 하나라도 빠지면 거절한다")
    void handleReportCompleted_RejectsMissingCriterion(String key) {
        // given
        Map<String, Object> evaluation = validEvaluation();
        criteriaOf(evaluation).remove(key);

        // when & then
        assertRejected(UUID.randomUUID(), evaluation, "evaluation.criteria_summary." + key + " is required");
    }

    @Test
    @DisplayName("#251: 기준 값이 Map이 아니면 빠진 기준으로 보고 거절한다")
    void handleReportCompleted_RejectsCriterionNotMap() {
        // given
        Map<String, Object> evaluation = validEvaluation();
        criteriaOf(evaluation).put("logic", 4);

        // when & then
        assertRejected(UUID.randomUUID(), evaluation, "evaluation.criteria_summary.logic is required");
    }

    @ParameterizedTest(name = "[{index}] score={0}")
    @MethodSource("invalidScores")
    @DisplayName("#251: 기준 점수가 null도 1~5 정수도 아니면 거절한다")
    void handleReportCompleted_RejectsInvalidScore(Object score) {
        // given
        Map<String, Object> evaluation = validEvaluation();
        Map<String, Object> learning = new HashMap<>();
        learning.put("score", score);
        criteriaOf(evaluation).put("learning", learning);

        // when & then
        assertRejected(UUID.randomUUID(), evaluation,
                "evaluation.criteria_summary.learning.score must be null or an integer from 1 to 5");
    }

    @Test
    @DisplayName("#251: evaluation_version은 확인하지 않고, 4.0처럼 정수값인 실수 점수와 null 점수는 통과해 4점으로 저장된다")
    void handleReportCompleted_AcceptsNullScoreIntegralDoubleAndAnyVersion() {
        // given: 논리성만 4.0, 나머지 6개 기준은 null
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.REPORT_REQUESTED, List.of());
        Map<String, Object> evaluation = validEvaluation();
        evaluation.remove("evaluation_version");
        criteriaOf(evaluation).put("logic", Map.of("score", 4.0));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        // when
        interviewFlowService.handleReportCompleted(reportCompleted(sessionId, evaluation, new CultureAxisData(0.1, 0.1)));

        // then: 저장한 리포트에서 4점, 총점 80으로 읽힌다
        ArgumentCaptor<DetailAnalysisReport> reportCaptor = ArgumentCaptor.forClass(DetailAnalysisReport.class);
        verify(detailAnalysisReportRepository).save(reportCaptor.capture());
        assertThat(reportCaptor.getValue().getCriterionScore("logic")).isEqualTo(4);
        assertThat(reportCaptor.getValue().getOverallScorePercentage()).isEqualTo(80);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_COMPLETED);
    }

    @Test
    @DisplayName("evaluation이 없으면 재처리 불가 예외로 거절한다")
    void handleReportCompleted_RejectsMissingEvaluation() {
        // given
        UUID sessionId = UUID.randomUUID();

        // when & then
        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(
                reportCompleted(sessionId, null, new CultureAxisData(0.1, 0.1))))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("evaluation is required");
        verifyNoInteractions(interviewSessionRepository, detailAnalysisReportRepository);
    }

    static Stream<String> assessmentCriteriaKeys() {
        return SkillCompetency.ASSESSMENT_CRITERIA_KEYS.stream();
    }

    /** AI는 Integer 1~5나 null만 보낸다. 범위 밖 정수, 소수, 정수값이 아닌 실수, 문자열·불리언·목록은 거절한다. */
    static Stream<Object> invalidScores() {
        return Stream.of(0, 6, -1, 4.5, 0.0, 6.0, "4", true, List.of(4));
    }

    /** 거부되면 메시지에 세션 ID가 붙고, 세션 조회·지원자 조회·리포트 저장·지원자 리포트 갱신이 하나도 일어나지 않는다. */
    private void assertRejected(UUID sessionId, Map<String, Object> evaluation, String reason) {
        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(
                reportCompleted(sessionId, evaluation, new CultureAxisData(0.1, 0.1))))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage(reason + " (interview_session_id=" + sessionId + ")");
        verifyNoInteractions(interviewSessionRepository, applicantRepository, detailAnalysisReportRepository,
                technicalSkillReportRepository, cultureReportRepository);
    }

    @Test
    @DisplayName("extracted_culturefit이 비어 있으면 재처리 불가 예외로 거절한다")
    void handleReportCompleted_RejectsMissingExtractedCulturefit() {
        UUID sessionId = UUID.randomUUID();

        assertThatThrownBy(() -> interviewFlowService.handleReportCompleted(new InterviewReportCompletedData(
                1L,
                sessionId,
                "홍길동",
                List.of("Spring"),
                List.of("Java"),
                validEvaluation(),
                Map.of(),
                new CultureAxisData(0.1, 0.1)
        )))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessage("extracted_culturefit is required");

        verifyNoInteractions(interviewSessionRepository);
    }

    @Test
    @DisplayName("질문 생성 결과를 처리하면 질문 요청 시각부터의 지연을 interview_question/completed로 기록한다")
    void handleQuestionGenerated_RecordsRoundtrip() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.WAITING_FOR_QUESTION)
                .transcript(List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")))
                .questionRequestedAt(LocalDateTime.now().minusSeconds(20))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L, sessionId, "S_02_00", 2, "다음 질문"));

        // then
        assertThat(roundtripCount("interview_question", "completed")).isEqualTo(1);
        assertThat(roundtripSeconds("interview_question", "completed")).isCloseTo(20.0, within(5.0));
    }

    @Test
    @DisplayName("중복 수신한 질문 생성 결과는 지연 타이머에 다시 기록하지 않는다")
    void handleQuestionGenerated_DoesNotRecordRoundtrip_ForDuplicateQuestion() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.QUESTION_READY)
                .transcript(List.of(InterviewTurnDTO.questionOnly("S_01_00", 1, "첫 질문")))
                .questionRequestedAt(LocalDateTime.now().minusSeconds(20))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L, sessionId, "S_01_00", 1, "첫 질문"));

        // then
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
    }

    @Test
    @DisplayName("질문 요청 시각이 없는 세션(컬럼 추가 전 요청)은 질문 생성 결과를 처리해도 지연을 기록하지 않는다")
    void handleQuestionGenerated_DoesNotRecordRoundtrip_WhenRequestedAtIsNull() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, InterviewSessionStatus.WAITING_FOR_QUESTION,
                List.of(new InterviewTurnDTO("S_01_00", 1, "첫 질문", "첫 답변")));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleQuestionGenerated(new InterviewQuestionGeneratedData(
                1L, sessionId, "S_02_00", 2, "다음 질문"));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.QUESTION_READY);
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
    }

    @Test
    @DisplayName("스크립트 저장 성공 결과를 처리하면 저장 요청 시각부터의 지연을 interview_transcript_save/completed로 기록한다")
    void handleTranscriptSaved_RecordsCompletedRoundtrip() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED)
                .transcriptSaveRequestedAt(LocalDateTime.now().minusSeconds(40))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, true));

        // then
        assertThat(roundtripCount("interview_transcript_save", "completed")).isEqualTo(1);
        assertThat(roundtripSeconds("interview_transcript_save", "completed")).isCloseTo(40.0, within(5.0));
        assertThat(roundtripCount("interview_transcript_save", "failed")).isZero();
    }

    @Test
    @DisplayName("스크립트 저장 실패 결과(saved=false)는 interview_transcript_save/failed로 기록하고, 예외 없이 끝내 세션이 재요청을 기다리게 한다")
    void handleTranscriptSaved_RecordsFailedRoundtrip_WhenNotSaved() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED)
                .transcriptSaveRequestedAt(LocalDateTime.now().minusSeconds(40))
                .aiRequestAttempts(2)
                .aiLastRequestedAt(REQUESTED_AT)
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, false));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        assertThat(session.getAiRequestAttempts()).isEqualTo(2);
        assertThat(session.getAiLastRequestedAt()).isEqualTo(REQUESTED_AT);
        verifyNoInteractions(domainEventPublisher);
        assertThat(roundtripCount("interview_transcript_save", "failed")).isEqualTo(1);
        assertThat(roundtripCount("interview_transcript_save", "completed")).isZero();
    }

    @Test
    @DisplayName("리포트 완료 결과를 처리하면 리포트 요청 시각부터의 지연을 interview_report/completed로 기록한다")
    void handleReportCompleted_RecordsRoundtrip() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.REPORT_REQUESTED)
                .reportRequestedAt(LocalDateTime.now().minusSeconds(60))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        // when
        interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId, validEvaluation(), new CultureAxisData(0.1, 0.1)));

        // then
        assertThat(roundtripCount("interview_report", "completed")).isEqualTo(1);
        assertThat(roundtripSeconds("interview_report", "completed")).isCloseTo(60.0, within(5.0));
    }

    @Test
    @DisplayName("이미 REPORT_COMPLETED인 세션의 리포트 재수신은 지연 타이머에 다시 기록하지 않는다")
    void handleReportCompleted_DoesNotRecordRoundtrip_WhenAlreadyCompleted() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.REPORT_COMPLETED)
                .reportRequestedAt(LocalDateTime.now().minusSeconds(60))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(applicantRepository.findWithLockByApplicantId(1L)).willReturn(Optional.of(applicant));
        given(detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(sessionId)).willReturn(Optional.empty());
        given(technicalSkillReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());
        given(cultureReportRepository.findByApplicant_ApplicantId(1L)).willReturn(Optional.empty());

        // when
        interviewFlowService.handleReportCompleted(reportCompleted(
                sessionId, validEvaluation(), new CultureAxisData(0.1, 0.1)));

        // then
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
    }

    @Test
    @DisplayName("이미 처리된(REPORT_REQUESTED) 세션의 스크립트 저장 결과 재수신은 지연 타이머에 기록하지 않는다")
    void handleTranscriptSaved_DoesNotRecordRoundtrip_WhenAlreadyProcessed() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.REPORT_REQUESTED)
                .transcriptSaveRequestedAt(LocalDateTime.now().minusSeconds(40))
                .build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));

        // when
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, true));

        // then
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        assertThat(meterRegistry.find("weiver.ai.roundtrip").timers()).isEmpty();
    }

    @Test
    @DisplayName("재요청한 첫 질문과 후속 질문의 내용은 최초 요청과 같고, 요청 횟수와 마지막 요청 시각만 바뀐다")
    void recoverStalled_RepublishesSameQuestionPayload() {
        // given
        Applicant applicant = applicant();
        given(applicantRepository.findByPublicId(APPLICANT_PUBLIC_ID)).willReturn(Optional.of(applicant));
        givenReadyPosting(applicant, posting(applicant));
        interviewFlowService.startInterview(APPLICANT_PUBLIC_ID, startRequest());
        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(interviewSessionRepository).save(sessionCaptor.capture());
        InterviewSession session = sessionCaptor.getValue();
        UUID sessionId = session.getInterviewSessionId();
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        LocalDateTime later = LocalDateTime.now().plusHours(1);

        // when
        LocalDateTime firstRequestedAt = session.getQuestionRequestedAt();
        assertThat(recover(session, later)).isEqualTo(RecoveryResult.RETRIED);
        assertThat(session.getAiRequestAttempts()).isEqualTo(2);
        assertThat(session.getAiLastRequestedAt()).isEqualTo(later);
        assertThat(session.getQuestionRequestedAt()).isEqualTo(firstRequestedAt);
        for (int sequence = 1; sequence <= 2; sequence++) {
            String code = "S_0" + sequence + "_00";
            interviewFlowService.handleQuestionGenerated(
                    new InterviewQuestionGeneratedData(1L, sessionId, code, sequence, "질문 " + sequence));
            interviewFlowService.submitAnswer(sessionId, APPLICANT_PUBLIC_ID,
                    new InterviewAnswerSubmitRequest(code, sequence, "답변 " + sequence));
            assertThat(recover(session, later)).isEqualTo(RecoveryResult.RETRIED);
        }

        // then
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher, times(6)).publishAfterCommit(eventCaptor.capture());
        List<EventEnvelope<?>> events = eventCaptor.getAllValues();
        for (int i = 0; i < events.size(); i += 2) {
            assertThat(events.get(i + 1).eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
            assertThat(events.get(i + 1).data()).isEqualTo(events.get(i).data());
            assertThat(events.get(i + 1).eventId()).isNotEqualTo(events.get(i).eventId());
        }
    }

    @Test
    @DisplayName("스크립트 저장과 리포트 단계도 최초 요청과 같은 내용을 다시 요청한다")
    void recoverStalled_RepublishesTranscriptSaveAndReport() {
        // given
        Applicant applicant = applicant();
        UUID sessionId = UUID.randomUUID();
        InterviewSession session = session(sessionId, applicant, posting(applicant), InterviewSessionStatus.FINISHED,
                List.of(new InterviewTurnDTO("S_01_00", 1, "기술 질문", "기술 답변"),
                        new InterviewTurnDTO("C_01_00", 2, "컬처 질문", "컬처 답변")));
        given(interviewSessionRepository.findByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        given(interviewSessionRepository.findWithLockByInterviewSessionId(sessionId)).willReturn(Optional.of(session));
        LocalDateTime later = LocalDateTime.now().plusHours(1);

        // when
        interviewFlowService.requestAnalysis(sessionId, APPLICANT_PUBLIC_ID);
        assertThat(recover(session, later)).isEqualTo(RecoveryResult.RETRIED);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        interviewFlowService.handleTranscriptSaved(new InterviewTranscriptSavedData(1L, sessionId, true));
        assertThat(session.getAiRequestAttempts()).isEqualTo(1);
        assertThat(recover(session, later)).isEqualTo(RecoveryResult.RETRIED);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);

        // then
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher, times(4)).publishAfterCommit(eventCaptor.capture());
        List<EventEnvelope<?>> events = eventCaptor.getAllValues();
        assertThat(events).extracting(EventEnvelope::eventType).containsExactly(
                EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED, EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED,
                EventType.INTERVIEW_REPORT_REQUESTED, EventType.INTERVIEW_REPORT_REQUESTED);
        assertThat(events.get(1).data()).isEqualTo(events.get(0).data());
        assertThat(events.get(3).data()).isEqualTo(events.get(2).data());
    }

    @ParameterizedTest
    @EnumSource(value = InterviewSessionStatus.class,
            names = {"WAITING_FOR_QUESTION", "TRANSCRIPT_SAVE_REQUESTED", "REPORT_REQUESTED"})
    @DisplayName("마지막 대기 시간까지 회신이 없으면 다시 요청하지 않고 FAILED로 끝낸다")
    void recoverStalled_FailsAfterLastWait(InterviewSessionStatus status) {
        // given
        InterviewSession session = stalled(applicant(), null, status, 3);

        // when & then
        assertThat(recover(session, REQUESTED_AT.plusMinutes(12).minusNanos(1))).isEqualTo(RecoveryResult.SKIPPED);
        assertThat(session.getSessionStatus()).isEqualTo(status);
        assertThat(recover(session, REQUESTED_AT.plusMinutes(12))).isEqualTo(RecoveryResult.FAILED);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FAILED);
        verifyNoInteractions(domainEventPublisher);
    }

    @ParameterizedTest(name = "[{index}] 공고 있음={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("공고가 없거나 인정된 분석이 없어 질문 요청을 만들 수 없는 세션은 횟수가 남아도 FAILED로 끝낸다")
    void recoverStalled_FailsQuestionWithoutUsableAnalysis(boolean hasPosting) {
        // given
        Applicant applicant = applicant();
        ApplicantJobPosting posting = hasPosting ? posting(applicant) : null;
        InterviewSession session = stalled(applicant, posting, InterviewSessionStatus.WAITING_FOR_QUESTION, 1);
        if (hasPosting) {
            given(interviewReadinessService.evaluate(posting))
                    .willReturn(blocked(PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED));
        }

        // when & then
        assertThat(recover(session, REQUESTED_AT.plusMinutes(3))).isEqualTo(RecoveryResult.FAILED);
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.FAILED);
        verifyNoInteractions(domainEventPublisher);
    }

    @Test
    @DisplayName("상태가 바뀌었거나 아직 기다리는 중이거나 탈퇴한 지원자의 세션은 건너뛴다")
    void recoverStalled_SkipsChangedOrNotDueOrWithdrawn() {
        // given
        InterviewSession changed = stalled(applicant(), null, InterviewSessionStatus.REPORT_REQUESTED, 1);
        InterviewSession notDue = stalled(applicant(), null, InterviewSessionStatus.REPORT_REQUESTED, 2);
        InterviewSession withdrawn = stalled(Applicant.builder().applicantId(2L).deleted(true).build(), null,
                InterviewSessionStatus.REPORT_REQUESTED, 1);

        // when & then
        assertThat(interviewFlowService.recoverStalled(changed.getInterviewSessionId(),
                InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED, WAITS, REQUESTED_AT.plusHours(1)))
                .isEqualTo(RecoveryResult.SKIPPED);
        assertThat(recover(notDue, REQUESTED_AT.plusMinutes(5))).isEqualTo(RecoveryResult.SKIPPED);
        assertThat(recover(withdrawn, REQUESTED_AT.plusHours(1))).isEqualTo(RecoveryResult.SKIPPED);
        assertThat(List.of(changed, notDue, withdrawn)).allSatisfy(session -> {
            assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
            assertThat(session.getAiLastRequestedAt()).isEqualTo(REQUESTED_AT);
        });
        verifyNoInteractions(domainEventPublisher);
    }

    private RecoveryResult recover(InterviewSession session, LocalDateTime now) {
        return interviewFlowService.recoverStalled(
                session.getInterviewSessionId(), session.getSessionStatus(), WAITS, now);
    }

    /** REQUESTED_AT에 마지막으로 요청한 세션. 잠금 조회로 찾을 수 있다. */
    private InterviewSession stalled(
            Applicant applicant, ApplicantJobPosting posting, InterviewSessionStatus status, int attempts) {
        InterviewSession session = InterviewSession.builder().applicant(applicant).jobPosting(posting)
                .quarter("2026Q4").sessionStatus(status)
                .aiRequestAttempts(attempts).aiLastRequestedAt(REQUESTED_AT).build();
        given(interviewSessionRepository.findWithLockByInterviewSessionId(session.getInterviewSessionId()))
                .willReturn(Optional.of(session));
        return session;
    }

    private long roundtripCount(String flow, String outcome) {
        var timer = meterRegistry.find("weiver.ai.roundtrip").tag("flow", flow).tag("outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    private double roundtripSeconds(String flow, String outcome) {
        return meterRegistry.get("weiver.ai.roundtrip").tag("flow", flow).tag("outcome", outcome).timer()
                .totalTime(java.util.concurrent.TimeUnit.SECONDS);
    }

    /** AI 평가(EvidenceReport) 발췌: status complete, 7개 기준. 논리성만 점수가 있고 나머지는 근거 부족(score null)이다. */
    private Map<String, Object> validEvaluation() {
        Map<String, Object> criteria = new LinkedHashMap<>();
        for (String key : SkillCompetency.ASSESSMENT_CRITERIA_KEYS) {
            Map<String, Object> unscored = new HashMap<>();
            unscored.put("score", null);
            unscored.put("assessment_status", "not_observed");
            criteria.put(key, unscored);
        }
        criteria.put("logic", Map.of("score", 4, "assessment_status", "scored", "evidence_ids", List.of("ev_0001")));

        Map<String, Object> evaluation = new LinkedHashMap<>();
        evaluation.put("status", "complete");
        evaluation.put("evaluation_version", "2026-11-12.1-evidence-boundaries-luna");
        evaluation.put("overall_score", null);
        evaluation.put("criteria_summary", criteria);
        return evaluation;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> criteriaOf(Map<String, Object> evaluation) {
        return (Map<String, Object>) evaluation.get("criteria_summary");
    }

    private InterviewReportCompletedData reportCompleted(
            UUID sessionId,
            Map<String, Object> evaluation,
            CultureAxisData cultureAxis
    ) {
        return new InterviewReportCompletedData(
                1L,
                sessionId,
                "홍길동",
                List.of("Spring", "Java"),
                List.of("Java"),
                evaluation,
                EXTRACTED_CULTUREFIT,
                cultureAxis
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    private Applicant applicant() {
        return Applicant.builder()
                .applicantId(1L)
                .publicId(APPLICANT_PUBLIC_ID)
                .name("홍길동")
                .build();
    }

    private InterviewStartRequest startRequest() {
        return new InterviewStartRequest("TECHNICAL", POSTING_PUBLIC_ID);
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

    private Resume applicationResume(Applicant applicant, ApplicantJobPosting posting) {
        return Resume.application(applicant, posting);
    }

    /** 본인 공고(잠금 조회)와 그 공고의 이력서가 있다. */
    private void givenPostingWithResume(Applicant applicant, ApplicantJobPosting posting) {
        given(applicantJobPostingService.requireOwnedPostingForUpdate(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .willReturn(posting);
        given(resumeService.findApplicationResume(posting))
                .willReturn(Optional.of(applicationResume(applicant, posting)));
    }

    /** 이력서가 있고 서류 분석의 최초 성공이 인정된 공고. */
    private void givenReadyPosting(Applicant applicant, ApplicantJobPosting posting) {
        givenPostingWithResume(applicant, posting);
        given(interviewReadinessService.evaluate(posting)).willReturn(ready("DEVELOPER", "BACKEND"));
    }

    private InterviewReadiness ready(String job, String role) {
        return new InterviewReadiness(POSTING_PUBLIC_ID, true, null, PostingAnalysisProgressStatus.COMPLETED,
                false, 100L, job, role);
    }

    /** 흐름 서비스는 available·guidance·retryable만 봐야 하므로 진행 상태는 사유와 맞추지 않는다. */
    private InterviewReadiness blocked(PostingAnalysisGuidanceType guidance) {
        boolean retryable = guidance != PostingAnalysisGuidanceType.ANALYSIS_NOT_STARTED
                && guidance != PostingAnalysisGuidanceType.ANALYSIS_IN_PROGRESS;
        return new InterviewReadiness(POSTING_PUBLIC_ID, false, guidance, PostingAnalysisProgressStatus.NOT_STARTED,
                retryable, null, null, null);
    }

    private InterviewQuestionRequestedData onlyQuestionRequest() {
        ArgumentCaptor<EventEnvelope<?>> eventCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher).publishAfterCommit(eventCaptor.capture());
        org.mockito.Mockito.verifyNoMoreInteractions(domainEventPublisher);
        assertThat(eventCaptor.getValue().eventType()).isEqualTo(EventType.INTERVIEW_QUESTION_REQUESTED);
        return (InterviewQuestionRequestedData) eventCaptor.getValue().data();
    }

    private TechnicalSkillReport completedAnalysis() {
        return TechnicalSkillReport.builder()
                .job("DEVELOPER")
                .role("BACKEND")
                .build();
    }

    /** 제출한 뒤 실패한 세션. reportRequestedAt이 null이면 스크립트 저장 단계에서 실패한 것이다. */
    private InterviewSession failedSession(
            UUID sessionId,
            LocalDateTime transcriptSaveRequestedAt,
            LocalDateTime reportRequestedAt
    ) {
        return InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant())
                .quarter("2026Q4")
                .sessionStatus(InterviewSessionStatus.FAILED)
                .transcriptSaveRequestedAt(transcriptSaveRequestedAt)
                .reportRequestedAt(reportRequestedAt)
                .build();
    }

    private InterviewSession session(
            UUID sessionId,
            Applicant applicant,
            InterviewSessionStatus status,
            List<InterviewTurnDTO> transcript
    ) {
        return session(sessionId, applicant, null, status, transcript);
    }

    private InterviewSession session(
            UUID sessionId,
            Applicant applicant,
            ApplicantJobPosting posting,
            InterviewSessionStatus status,
            List<InterviewTurnDTO> transcript
    ) {
        return InterviewSession.builder()
                .interviewSessionId(sessionId)
                .applicant(applicant)
                .jobPosting(posting)
                .quarter("2026Q2")
                .sessionStatus(status)
                .transcript(transcript)
                .build();
    }
}
