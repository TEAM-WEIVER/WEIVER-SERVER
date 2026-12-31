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
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.exception.NonRetryableEventException;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.event.util.EventIds;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.metrics.AiRoundtripMetrics;
import com.weiver.global.metrics.type.AiFlow;
import com.weiver.global.metrics.type.AiOutcome;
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
import com.weiver.interview.event.dto.InterviewReportRequestedData;
import com.weiver.interview.event.dto.InterviewTranscriptSaveRequestedData;
import com.weiver.interview.event.dto.InterviewTranscriptSavedData;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.service.InterviewQuestionVoiceService.QuestionVoiceCommand;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.InterviewReadiness;
import com.weiver.jobposting.service.InterviewReadinessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class InterviewFlowService {

    private static final String SKILL_QUESTION_PREFIX = "S_";
    private static final String CULTURE_QUESTION_PREFIX = "C_";
    private static final String END_QUESTION_PREFIX = "E_";
    /** 지원 공고 공개 ID 형식(#230 ApplicantJobPostingController.PUBLIC_ID_PATTERN과 같은 36자 UUID 표기). */
    private static final Pattern POSTING_PUBLIC_ID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final ApplicantRepository applicantRepository;
    private final InterviewSessionRepository interviewSessionRepository;
    private final TechnicalSkillReportRepository technicalSkillReportRepository;
    private final DetailAnalysisReportRepository detailAnalysisReportRepository;
    private final CultureReportRepository cultureReportRepository;
    private final CulturefitAxisService culturefitAxisService;
    private final DomainEventPublisher domainEventPublisher;
    private final SimpMessagingTemplate messagingTemplate;
    private final InterviewQuestionVoiceService interviewQuestionVoiceService;
    private final AiRoundtripMetrics aiRoundtripMetrics;
    private final ResumeService resumeService;
    private final ApplicantJobPostingService applicantJobPostingService;
    private final InterviewReadinessService interviewReadinessService;

    /** {@link #recoverStalled} 결과. */
    public enum RecoveryResult { SKIPPED, RETRIED, FAILED }

    /**
     * 선택한 지원 공고로 새 면접 세션을 만들고 첫 질문 생성 요청 이벤트를 발행한다.
     * 공고별 서류 분석의 최초 성공이 있어야 시작할 수 있으며(#261), 여기서 분석을 요청하지는 않는다.
     *
     * <p>STOMP 요청은 {@code @Valid}를 거치지 않으므로 posting_public_id 형식을 여기서 검증한다.
     * 실패는 {@link BusinessException}으로 던져 WebSocket 컨트롤러가 ERROR 메시지로 돌려주게 한다.
     */
    public InterviewStartResponse startInterview(String applicantPublicId, InterviewStartRequest request) {
        String postingPublicId = requireValidPostingPublicId(request);
        Applicant applicant = applicantRepository.findByPublicId(applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.APPLICANT_NOT_FOUND));
        // 공고 행을 잠가 분석 회신·공고 수정과 같은 상태를 기준으로 판정한다. 잠금 전 값이 영속성 컨텍스트에 남지 않도록
        // 이 공고를 일반 조회로 먼저 읽지 않는다.
        ApplicantJobPosting posting =
                applicantJobPostingService.requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        if (resumeService.findApplicationResume(posting).isEmpty()) {
            throw new BusinessException(ErrorCode.RESUME_NOT_FOUND);
        }
        InterviewReadiness readiness = requireReadyAnalysis(posting);

        InterviewSession session = InterviewSession.builder()
                .applicant(applicant)
                .jobPosting(posting)
                .quarter(currentQuarter())
                .sessionStatus(InterviewSessionStatus.STARTED)
                .build();

        interviewSessionRepository.save(session);
        session.markQuestionRequested();
        publishQuestionRequested(session, readiness, null, 1);

        return new InterviewStartResponse(
                session.getInterviewSessionId(),
                session.getSessionStatus().name()
        );
    }

    /**
     * 지원자 답변을 기존 질문 turn에 반영하고 다음 질문 생성 요청 이벤트를 발행한다.
     *
     * <p>job·role은 세션에 저장된 공고의 최초 성공 분석에서 다시 읽는다. 공고가 없는 과거 세션이나 인정된 성공이 없는 세션은
     * 다른 값으로 메우지 않고 거절한다.
     *
     * <p>이미 보낸 답변은 바꿀 수 없다. 답변이 바뀌면 AI 요청의 해시가 달라져 같은 질문의 재요청이 계속 실패한다(#280).
     *
     * @throws BusinessException {@link #validateAnswerTarget}과 같은 기준으로 거절한다
     */
    public InterviewWebSocketMessageResponse submitAnswer(
            UUID interviewSessionId,
            String applicantPublicId,
            InterviewAnswerSubmitRequest request
    ) {
        InterviewSession session = getSessionForApplicant(interviewSessionId, applicantPublicId);
        requireAnswerable(session, request.questionCode(), request.sequence());
        InterviewReadiness readiness = requireReadyAnalysis(session.getJobPosting());

        InterviewTurnDTO answeredTurn = session.updateAnswer(
                request.questionCode(),
                request.sequence(),
                request.answer()
        );
        session.markQuestionRequested();
        publishQuestionRequested(session, readiness, answeredTurn, answeredTurn.sequence() + 1);
        return InterviewWebSocketMessageResponse.answerAccepted(session.getInterviewSessionId());
    }

    /**
     * 답변 녹음을 외부 STT로 보내기 전에, 이 질문에 지금 답변할 수 있는지 먼저 검증한다(읽기 전용).
     * 불필요한 외부 호출을 막기 위한 사전 검증이며, 실제 반영 시 {@link #submitAnswer}가 다시 검증한다.
     * 다음 질문을 요청할 수 없는 세션(공고가 없는 과거 세션, 공고에 인정된 분석 성공이 없는 세션)도 여기서 거절한다.
     *
     * @throws BusinessException 타인 세션({@link ErrorCode#FORBIDDEN}), 종료된 세션({@link ErrorCode#INTERVIEW_ALREADY_COMPLETED}),
     *                           질문 대기 상태가 아님({@link ErrorCode#INTERVIEW_QUESTION_NOT_READY}),
     *                           대상 질문이 없거나 이미 답변함({@link ErrorCode#BAD_REQUEST}),
     *                           공고가 없거나 인정된 분석 성공이 없음({@link ErrorCode#APPLICANT_ANALYSIS_NOT_COMPLETED})
     */
    @Transactional(readOnly = true)
    public void validateAnswerTarget(
            UUID interviewSessionId,
            String applicantPublicId,
            String questionCode,
            Integer sequence
    ) {
        InterviewSession session = getSessionForApplicant(interviewSessionId, applicantPublicId);
        requireAnswerable(session, questionCode, sequence);
        requireReadyAnalysis(session.getJobPosting());
    }

    /**
     * AI가 생성한 질문을 transcript에 append하고, 종료 질문이면 종료 처리한다.
     * 기다리던 순번의 질문만 받는다. 중복되거나 늦게 온 질문은 로그만 남기고 상태를 바꾸지 않는다(#280).
     * 일반 질문은 커밋 후 TTS 작업을 전용 스레드풀에 넘기며, QUESTION_READY(텍스트 + 음성)는 그쪽에서 푸시한다.
     */
    public void handleQuestionGenerated(InterviewQuestionGeneratedData data) {
        long receivedAtNanos = System.nanoTime();
        validateQuestionGenerated(data);

        InterviewSession session = getSessionForUpdate(data.interviewSessionId());
        validateEventApplicant(session, data.applicantId());

        if (session.getSessionStatus() != InterviewSessionStatus.WAITING_FOR_QUESTION
                || data.sequence() != session.nextQuestionSequence()) {
            log.warn("[Interview] 기다리지 않는 질문 회신을 무시합니다. sessionId={}, status={}, sequence={}",
                    session.getInterviewSessionId(), session.getSessionStatus(), data.sequence());
            return;
        }

        session.appendQuestion(data.nextQuestionCode(), data.sequence(), data.question());
        aiRoundtripMetrics.record(AiFlow.INTERVIEW_QUESTION, AiOutcome.COMPLETED, session.getQuestionRequestedAt());

        if (isEndQuestion(data.nextQuestionCode())) {
            // 면접 Q&A 종료 표시까지만. 실제 제출(transcript 저장 요청)은 구직자가
            // requestAnalysis로 직접 요청할 때 시작한다. 종료 질문은 TTS 대상이 아니다.
            session.updateStatus(InterviewSessionStatus.FINISHED);
            sendInterviewMessage(
                    session,
                    InterviewWebSocketMessageResponse.interviewFinished(session.getInterviewSessionId())
            );
            return;
        }

        session.updateStatus(InterviewSessionStatus.QUESTION_READY);

        InterviewTurnDTO question = session.getTranscript().get(session.getTranscript().size() - 1);
        QuestionVoiceCommand command = new QuestionVoiceCommand(
                session.getInterviewSessionId(),
                session.getApplicant().getPublicId(),
                question.questionCode(),
                question.sequence(),
                question.question(),
                receivedAtNanos
        );
        // 커밋된 뒤에 TTS를 시작한다. 트랜잭션·리스너 스레드 안에서는 TTS를 부르지 않는다.
        runAfterCommit(() -> interviewQuestionVoiceService.dispatch(command));
    }

    /**
     * 구직자가 종료된 면접의 분석(최종 평가)을 직접 요청한다("면접 결과 제출하기").
     *
     * <p>AI 서버에 transcript 저장을 요청하고, 저장 완료 이벤트를 받으면 이어서 리포트 생성을 요청한다.
     * 제출한 뒤 실패한 면접은 다시 제출할 수 있으며 transcript 저장부터 다시 한다(#280).
     *
     * @throws BusinessException 면접이 종료되지 않았거나({@link ErrorCode#INTERVIEW_NOT_FINISHED}),
     *                           이미 분석을 요청했거나({@link ErrorCode#INTERVIEW_ANALYSIS_ALREADY_REQUESTED}),
     *                           제출하기 전에 실패한 경우({@link ErrorCode#INTERVIEW_NOT_SUBMITTABLE})
     */
    public InterviewAnalysisSubmitResponse requestAnalysis(UUID interviewSessionId, String applicantPublicId) {
        InterviewSession session = getSessionForApplicant(interviewSessionId, applicantPublicId);
        InterviewSessionStatus status = session.getSessionStatus();

        if (status == InterviewSessionStatus.FAILED && session.getTranscriptSaveRequestedAt() == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_SUBMITTABLE);
        }
        if (status != InterviewSessionStatus.FINISHED && status != InterviewSessionStatus.FAILED) {
            throw new BusinessException(isSubmitted(status)
                    ? ErrorCode.INTERVIEW_ANALYSIS_ALREADY_REQUESTED
                    : ErrorCode.INTERVIEW_NOT_FINISHED);
        }

        publishTranscriptSaveRequested(session);
        session.markTranscriptSaveRequested();

        return new InterviewAnalysisSubmitResponse(
                session.getInterviewSessionId(),
                session.getSessionStatus().name()
        );
    }

    /**
     * AI 서버의 transcript 저장 완료를 반영하고 최종 리포트 생성 요청 이벤트를 발행한다.
     * 이미 처리했거나 실패로 끝난 세션의 늦은 회신은 로그만 남기고 상태를 바꾸지 않는다(#280).
     * 저장하지 못했다는 회신도 상태를 바꾸지 않는다. 자동 재요청을 켰으면 {@link InterviewRecoveryScheduler}가 시간이 지난 뒤 다시 요청한다.
     */
    public void handleTranscriptSaved(InterviewTranscriptSavedData data) {
        validateTranscriptSaved(data);

        InterviewSession session = getSessionForUpdate(data.interviewSessionId());
        validateEventApplicant(session, data.applicantId());

        if (session.getSessionStatus() == InterviewSessionStatus.FAILED
                || isTranscriptAlreadyProcessed(session.getSessionStatus())) {
            log.warn("[Interview] 늦게 온 스크립트 저장 회신을 무시합니다. sessionId={}, status={}, saved={}",
                    session.getInterviewSessionId(), session.getSessionStatus(), data.saved());
            return;
        }
        if (session.getSessionStatus() != InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED) {
            throw new NonRetryableEventException("interview transcript saved event is out of order");
        }
        if (!Boolean.TRUE.equals(data.saved())) {
            aiRoundtripMetrics.record(
                    AiFlow.INTERVIEW_TRANSCRIPT_SAVE, AiOutcome.FAILED, session.getTranscriptSaveRequestedAt());
            log.warn("[Interview] AI가 스크립트를 저장하지 못했습니다. sessionId={}, attempts={}",
                    session.getInterviewSessionId(), session.requestAttempts());
            return;
        }
        aiRoundtripMetrics.record(
                AiFlow.INTERVIEW_TRANSCRIPT_SAVE, AiOutcome.COMPLETED, session.getTranscriptSaveRequestedAt());

        session.updateStatus(InterviewSessionStatus.TRANSCRIPT_SAVED);
        publishReportRequested(session);
        session.markReportRequested();
    }

    /**
     * AI 최종 평가 결과를 interview_session_id 기준으로 저장하거나 갱신한다.
     *
     * <p>저장 대상은 다음과 같다.
     * <ul>
     *   <li>{@code DetailAnalysisReport.skillAnalysis} — {@code evaluation} 원문(criteria_summary, evidence 등. overall_score는 항상 null)</li>
     *   <li>{@code DetailAnalysisReport.cultureAnalysis} — {@code extracted_culturefit}, AI가 보낸
     *       {@code culture_axis}(x/y 좌표), 서버가 파생한 {@code culture_axis_scores}(4축 원점수 평균)</li>
     *   <li>{@code DetailAnalysisReport.skillTags} — 이 면접의 {@code skill_tags}(없으면 빈 목록). 리포트 상세가 읽는다</li>
     *   <li>지원자 단위 {@code TechnicalSkillReport} 스킬 태그 · {@code CultureReport} 컬처핏 스타일</li>
     * </ul>
     *
     * <p>리포트를 요청한 적이 있으면 실패했거나 다시 제출한 세션의 늦은 리포트도 받아 완료한다. 제출한 뒤에는 답변이
     * 바뀌지 않아 이전 시도의 리포트도 같은 면접 내용을 평가한 것이다(#280).
     *
     * <p>지원자 단위 리포트는 여러 세션의 회신과 공통 분석 완료가 함께 쓰므로 지원자 행을 잠가 직렬화한다.
     */
    public void handleReportCompleted(InterviewReportCompletedData data) {
        validateReportCompleted(data);

        // 세션과 리포트를 읽기 전에 잠가야 앞선 회신이 커밋한 상태로 판정한다. 지원자가 없어도 세션 오류를 먼저 알린다.
        Optional<Applicant> lockedApplicant = applicantRepository.findWithLockByApplicantId(data.applicantId());
        InterviewSession session = getSessionForUpdate(data.interviewSessionId());
        validateEventApplicant(session, data.applicantId());

        if (session.getSessionStatus() != InterviewSessionStatus.REPORT_REQUESTED
                && session.getSessionStatus() != InterviewSessionStatus.REPORT_COMPLETED
                && session.getReportRequestedAt() == null) {
            throw new NonRetryableEventException("interview report completed event is out of order");
        }

        // 재수신(REPORT_COMPLETED)과 FAILED·TRANSCRIPT_SAVE_REQUESTED에서 받은 늦은 리포트는 지연 지표에 넣지 않는다.
        // 재제출이 REPORT_REQUESTED까지 간 뒤 온 이전 시도의 리포트는 새 회신과 구분할 수 없어 짧은 지연으로 기록된다.
        boolean wasReportRequested = session.getSessionStatus() == InterviewSessionStatus.REPORT_REQUESTED;

        Applicant applicant = lockedApplicant
                .orElseThrow(() -> new BusinessException(ErrorCode.APPLICANT_NOT_FOUND));

        upsertDetailAnalysisReport(applicant, session, data);
        updateTechnicalSkillTags(applicant, data);
        updateCulturefitStyle(applicant, data);

        session.updateStatus(InterviewSessionStatus.REPORT_COMPLETED);
        if (wasReportRequested) {
            aiRoundtripMetrics.record(AiFlow.INTERVIEW_REPORT, AiOutcome.COMPLETED, session.getReportRequestedAt());
        }
    }

    /**
     * 시간이 지나도 AI 회신이 없는 세션에 같은 단계를 다시 요청한다. 정한 횟수를 다 썼으면 FAILED로 끝낸다(#280).
     * 세션 행을 잠근 뒤 조건을 다시 확인하므로, 그 사이 회신이 왔거나 다른 서버가 먼저 재요청했으면 건너뛴다.
     *
     * @param expected 후보를 찾을 때의 상태
     * @param waits    n번째 요청 뒤 기다릴 시간의 목록. 길이가 최초 요청을 포함한 최대 요청 횟수다
     * @param now      호출자가 잠금 전에 읽은 시각
     */
    public RecoveryResult recoverStalled(
            UUID interviewSessionId,
            InterviewSessionStatus expected,
            List<Duration> waits,
            LocalDateTime now
    ) {
        InterviewSession session = getSessionForUpdate(interviewSessionId);
        if (session.getSessionStatus() != expected
                || session.getApplicant().isDeleted()
                || !session.isAiRequestOverdue(waits, now)) {
            return RecoveryResult.SKIPPED;
        }
        if (session.requestAttempts() >= waits.size() || !republish(session)) {
            log.error("[Interview] AI 회신을 받지 못해 면접을 실패로 끝냅니다. sessionId={}, status={}, attempts={}",
                    interviewSessionId, expected, session.requestAttempts());
            session.updateStatus(InterviewSessionStatus.FAILED);
            return RecoveryResult.FAILED;
        }
        session.markRerequested(now);
        return RecoveryResult.RETRIED;
    }

    /** 현재 단계의 최초 요청과 같은 내용을 다시 발행한다. 공고나 분석이 없어 질문 요청을 만들 수 없으면 false다. */
    private boolean republish(InterviewSession session) {
        switch (session.getSessionStatus()) {
            case WAITING_FOR_QUESTION -> {
                ApplicantJobPosting posting = session.getJobPosting();
                InterviewReadiness readiness = posting == null ? null : interviewReadinessService.evaluate(posting);
                if (readiness == null || !readiness.available()) {
                    return false;
                }
                List<InterviewTurnDTO> turns = session.getTranscript();
                InterviewTurnDTO lastTurn = turns.isEmpty() ? null : turns.get(turns.size() - 1);
                publishQuestionRequested(session, readiness, lastTurn, session.nextQuestionSequence());
            }
            case TRANSCRIPT_SAVE_REQUESTED -> publishTranscriptSaveRequested(session);
            case REPORT_REQUESTED -> publishReportRequested(session);
            default -> throw new IllegalStateException("AI를 기다리는 상태가 아닙니다: " + session.getSessionStatus());
        }
        return true;
    }

    /**
     * 면접 세션 기준으로 상세 분석 리포트를 upsert한다(재수신 시 같은 행을 갱신해 멱등).
     */
    private void upsertDetailAnalysisReport(
            Applicant applicant,
            InterviewSession session,
            InterviewReportCompletedData data
    ) {
        Map<String, Object> skillAnalysis = new LinkedHashMap<>(data.evaluation());
        Map<String, Object> cultureAnalysis = toCultureAnalysis(data);
        List<String> skillTags = data.skillTags() == null ? List.of() : data.skillTags();

        detailAnalysisReportRepository.findByInterviewSession_InterviewSessionId(data.interviewSessionId())
                .ifPresentOrElse(
                        report -> report.updateAnalysis(skillAnalysis, cultureAnalysis, skillTags),
                        () -> detailAnalysisReportRepository.save(DetailAnalysisReport.builder()
                                .applicant(applicant)
                                .interviewSession(session)
                                .skillAnalysis(skillAnalysis)
                                .cultureAnalysis(cultureAnalysis)
                                .skillTags(skillTags)
                                .build())
                );
    }

    /**
     * 컬처핏 jsonb payload를 구성한다. AI가 좌표를 보내지 않으면 10개 가치 점수로 직접 계산한다.
     */
    private Map<String, Object> toCultureAnalysis(InterviewReportCompletedData data) {
        Map<String, Double> traits = data.extractedCulturefit();
        CulturefitAxisService.AxisPoint cultureAxis = resolveCultureAxis(data);

        Map<String, Object> axis = new LinkedHashMap<>();
        axis.put("x_axis", cultureAxis.x());
        axis.put("y_axis", cultureAxis.y());

        Map<String, Object> cultureAnalysis = new LinkedHashMap<>();
        cultureAnalysis.put("extracted_culturefit", traits);
        cultureAnalysis.put("culture_axis", axis);
        cultureAnalysis.put("culture_axis_scores", culturefitAxisService.calculateAxisScores(traits));
        return cultureAnalysis;
    }

    /**
     * AI가 보낸 좌표를 쓰고, 누락됐거나 값이 비어 있으면 10개 가치 점수로 직접 계산한다.
     */
    private CulturefitAxisService.AxisPoint resolveCultureAxis(InterviewReportCompletedData data) {
        InterviewReportCompletedData.CultureAxisData cultureAxis = data.cultureAxis();
        if (cultureAxis == null || cultureAxis.xAxis() == null || cultureAxis.yAxis() == null) {
            return culturefitAxisService.calculateAxis(data.extractedCulturefit());
        }
        return new CulturefitAxisService.AxisPoint(cultureAxis.xAxis(), cultureAxis.yAxis());
    }

    /**
     * 면접에서 도출된 스킬 태그와 사용자 제공 태그를 기술 리포트에 반영한다.
     * 면접은 지원자 공통 프로필 분석을 요구하지 않으므로(#261) 리포트가 없을 수 있다. 없으면 태그만으로
     * 만들고 job·role은 비워 둔다. 비어 있는 태그 목록은 반영하지 않으며, 모두 비면 만들지 않는다.
     */
    private void updateTechnicalSkillTags(Applicant applicant, InterviewReportCompletedData data) {
        technicalSkillReportRepository.findByApplicant_ApplicantId(applicant.getApplicantId())
                .ifPresentOrElse(
                        report -> report.updateSkillTags(data.skillTags(), data.userProvidedTags()),
                        () -> saveTechnicalSkillTags(applicant, data)
                );
    }

    private void saveTechnicalSkillTags(Applicant applicant, InterviewReportCompletedData data) {
        if (CollectionUtils.isEmpty(data.skillTags()) && CollectionUtils.isEmpty(data.userProvidedTags())) {
            return;
        }
        TechnicalSkillReport report = TechnicalSkillReport.builder().applicant(applicant).build();
        report.updateSkillTags(data.skillTags(), data.userProvidedTags());
        technicalSkillReportRepository.save(report);
    }

    /**
     * 컬처핏 좌표가 속한 사분면으로 컬처핏 스타일을 갱신한다. 컬처핏 태그는 프로필 분석 결과를 유지한다.
     */
    private void updateCulturefitStyle(Applicant applicant, InterviewReportCompletedData data) {
        CulturefitStyle style = culturefitAxisService.resolveStyle(resolveCultureAxis(data));

        cultureReportRepository.findByApplicant_ApplicantId(applicant.getApplicantId())
                .ifPresentOrElse(
                        report -> report.updateCulturefitStyle(style),
                        () -> cultureReportRepository.save(CultureReport.builder()
                                .applicant(applicant)
                                .culturefitStyles(style)
                                .build())
                );
    }

    /**
     * 다음 질문 생성 요청 payload를 세션 공고의 분석 결과와 마지막 답변 기준으로 구성한다.
     *
     * @param readiness 세션에 저장된 공고의 면접 가능 판정
     */
    private void publishQuestionRequested(
            InterviewSession session,
            InterviewReadiness readiness,
            InterviewTurnDTO lastTurn,
            Integer nextSequence
    ) {
        Applicant applicant = session.getApplicant();

        InterviewQuestionRequestedData data = new InterviewQuestionRequestedData(
                applicant.getApplicantId(),
                applicant.getName(),
                postingPublicId(session),
                session.getInterviewSessionId(),
                lastTurn != null ? lastTurn.questionCode() : null,
                nextSequence,
                readiness.job(),
                readiness.role(),
                new InterviewQuestionRequestedData.LastInterviewData(
                        lastTurn != null ? lastTurn.question() : null,
                        lastTurn != null ? lastTurn.answer() : null
                )
        );

        domainEventPublisher.publishAfterCommit(EventEnvelope.request(
                EventType.INTERVIEW_QUESTION_REQUESTED,
                data,
                EventIds.newEventId()
        ));
    }

    /**
     * 공고의 최초 성공 분석으로 면접할 수 있는지 확인하고 판정 결과를 돌려준다. 판정 기준은 {@link InterviewReadinessService}에만 둔다.
     *
     * @param posting 세션에 연결할(또는 연결된) 공고. #234 이전에 만든 세션이면 null이다
     */
    private InterviewReadiness requireReadyAnalysis(ApplicantJobPosting posting) {
        if (posting == null) {
            throw new BusinessException(ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED,
                    "지원 공고가 연결되지 않은 면접은 이어서 진행할 수 없습니다. 공고를 선택해 새 면접을 시작해 주세요.");
        }
        InterviewReadiness readiness = interviewReadinessService.evaluate(posting);
        if (!readiness.available()) {
            throw new BusinessException(
                    ErrorCode.APPLICANT_ANALYSIS_NOT_COMPLETED, rejectionMessage(readiness));
        }
        return readiness;
    }

    private static String rejectionMessage(InterviewReadiness readiness) {
        return switch (readiness.guidance()) {
            case ANALYSIS_NOT_STARTED -> "공고 분석을 시작하지 않았습니다. 분석을 완료한 뒤 면접을 진행해 주세요.";
            case ANALYSIS_IN_PROGRESS -> "공고 분석이 진행 중입니다. 분석이 끝난 뒤 면접을 진행해 주세요.";
            case JD_ANALYSIS_FAILED -> "공고 내용 분석에 실패했습니다. 분석을 다시 요청해 주세요.";
            case JD_CONTENT_INSUFFICIENT ->
                    "공고 내용이 부족합니다. 자격요건과 주요업무를 보완한 뒤 분석을 다시 요청해 주세요.";
            case DOCUMENT_ANALYSIS_FAILED -> "지원 서류 분석에 실패했습니다. 분석을 다시 요청해 주세요.";
            case PORTFOLIO_NOT_ANALYZED ->
                    "포트폴리오를 분석하지 못했습니다. 포트폴리오 파일을 확인한 뒤 분석을 다시 요청해 주세요.";
            // 인정된 성공에 직군·직무가 없으면 서류 편집과 재분석이 모두 막혀 있어 재요청을 안내하지 않는다.
            case JOB_ROLE_UNRESOLVED -> readiness.retryable()
                    ? "지원 직군과 직무를 확인하지 못했습니다. 지원 서류를 보완한 뒤 분석을 다시 요청해 주세요."
                    : "지원 직군과 직무를 확인하지 못해 이 공고로는 면접을 진행할 수 없습니다.";
        };
    }

    /**
     * 종료된 면접 transcript를 기술/컬처 섹션으로 나누어 AI 서버 저장 요청 이벤트로 발행한다.
     */
    private void publishTranscriptSaveRequested(InterviewSession session) {
        InterviewTranscriptSaveRequestedData data = new InterviewTranscriptSaveRequestedData(
                session.getApplicant().getApplicantId(),
                session.getInterviewSessionId(),
                new InterviewTranscriptSaveRequestedData.TranscriptSectionData(toTranscriptTurns(session, SKILL_QUESTION_PREFIX)),
                new InterviewTranscriptSaveRequestedData.TranscriptSectionData(toTranscriptTurns(session, CULTURE_QUESTION_PREFIX))
        );

        domainEventPublisher.publishAfterCommit(EventEnvelope.request(
                EventType.INTERVIEW_TRANSCRIPT_SAVE_REQUESTED,
                data,
                EventIds.newEventId()
        ));
    }

    private String postingPublicId(InterviewSession session) {
        return session.getJobPosting() == null ? null : session.getJobPosting().getPublicId();
    }

    /**
     * 저장된 transcript를 기반으로 AI 서버에 최종 리포트 생성을 요청한다.
     */
    private void publishReportRequested(InterviewSession session) {
        InterviewReportRequestedData data = new InterviewReportRequestedData(
                session.getApplicant().getApplicantId(),
                postingPublicId(session),
                session.getInterviewSessionId()
        );

        domainEventPublisher.publishAfterCommit(EventEnvelope.request(
                EventType.INTERVIEW_REPORT_REQUESTED,
                data,
                EventIds.newEventId()
        ));
    }

    /**
     * 면접 진행 상태를 연결된 지원자 WebSocket 구독 채널로 전송한다.
     */
    private void sendInterviewMessage(InterviewSession session, InterviewWebSocketMessageResponse response) {
        String applicantPublicId = session.getApplicant().getPublicId();
        runAfterCommit(() -> messagingTemplate.convertAndSendToUser(
                applicantPublicId,
                "/queue/interviews",
                response
        ));
    }

    /**
     * 트랜잭션이 있으면 커밋 후에, 없으면 즉시 실행한다.
     */
    private void runAfterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private List<InterviewTranscriptSaveRequestedData.TranscriptTurnData> toTranscriptTurns(
            InterviewSession session,
            String questionPrefix
    ) {
        return session.getTranscript().stream()
                .filter(Objects::nonNull)
                .filter(turn -> turn.questionCode() != null && turn.questionCode().startsWith(questionPrefix))
                .map(turn -> new InterviewTranscriptSaveRequestedData.TranscriptTurnData(
                        turn.question(),
                        turn.answer()
                ))
                .toList();
    }

    private InterviewSession getSession(UUID interviewSessionId) {
        return interviewSessionRepository.findByInterviewSessionId(interviewSessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
    }

    /** AI 회신 처리와 재요청용. 같은 세션의 다른 변경이 끝나기를 기다렸다가 그 결과를 읽어, 정상 회신이 버전 충돌로 DLQ에 가지 않게 한다. */
    private InterviewSession getSessionForUpdate(UUID interviewSessionId) {
        return interviewSessionRepository.findWithLockByInterviewSessionId(interviewSessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
    }

    private InterviewSession getSessionForApplicant(UUID interviewSessionId, String applicantPublicId) {
        InterviewSession session = getSession(interviewSessionId);
        if (!Objects.equals(session.getApplicant().getPublicId(), applicantPublicId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return session;
    }

    private void validateEventApplicant(InterviewSession session, Long applicantId) {
        if (!Objects.equals(session.getApplicant().getApplicantId(), applicantId)) {
            throw new NonRetryableEventException("applicant_id does not match interview_session_id");
        }
    }

    private void validateQuestionGenerated(InterviewQuestionGeneratedData data) {
        if (data.applicantId() == null) {
            throw new NonRetryableEventException("applicant_id is required");
        }
        if (data.interviewSessionId() == null) {
            throw new NonRetryableEventException("interview_session_id is required");
        }
        if (data.nextQuestionCode() == null || data.nextQuestionCode().isBlank()) {
            throw new NonRetryableEventException("next_question_code is required");
        }
        if (data.sequence() == null) {
            throw new NonRetryableEventException("sequence is required");
        }
        if (data.question() == null || data.question().isBlank()) {
            throw new NonRetryableEventException("question is required");
        }
    }

    private void validateTranscriptSaved(InterviewTranscriptSavedData data) {
        if (data.applicantId() == null) {
            throw new NonRetryableEventException("applicant_id is required");
        }
        if (data.interviewSessionId() == null) {
            throw new NonRetryableEventException("interview_session_id is required");
        }
        if (data.saved() == null) {
            throw new NonRetryableEventException("saved is required");
        }
    }

    private void validateReportCompleted(InterviewReportCompletedData data) {
        if (data.applicantId() == null) {
            throw new NonRetryableEventException("applicant_id is required");
        }
        if (data.interviewSessionId() == null) {
            throw new NonRetryableEventException("interview_session_id is required");
        }
        if (data.evaluation() == null) {
            throw new NonRetryableEventException("evaluation is required");
        }
        if (data.extractedCulturefit() == null || data.extractedCulturefit().isEmpty()) {
            throw new NonRetryableEventException("extracted_culturefit is required");
        }
        validateEvaluation(data.evaluation(), data.interviewSessionId());
    }

    /**
     * AI 평가(EvidenceReport) 중 서버가 점수 계산에 쓰는 필드만 확인한다(#251). 나머지 형식 검증은 AI가 발행 전에 한다.
     *
     * <ul>
     *   <li>{@code status}가 {@code complete}</li>
     *   <li>{@code criteria_summary}에 7개 기준({@link SkillCompetency#ASSESSMENT_CRITERIA_KEYS})이 모두 있음</li>
     *   <li>각 기준의 {@code score}가 null(근거 부족) 또는 1~5 정수</li>
     * </ul>
     *
     * <p>서버가 화면에 함께 읽는 {@code rationale}·{@code evidence_ids}·{@code evidence}는 검증하지 않는다. 없으면 빈 값으로
     * 읽는다. {@code evaluation_version}도 보지 않는다(#251 결정).
     *
     * <p>실패하면 저장하지 않고 재처리 불가로 거부한다. 공통 리스너가 에러 로그를 남기고 DLQ로 보내며, 세션
     * 상태는 바뀌지 않는다. 운영자가 멈춘 세션을 바로 찾도록 메시지에 세션 ID를 넣는다.
     */
    private void validateEvaluation(Map<String, Object> evaluation, UUID interviewSessionId) {
        String where = " (interview_session_id=" + interviewSessionId + ")";
        if (!DetailAnalysisReport.EVALUATION_STATUS_COMPLETE.equals(evaluation.get(DetailAnalysisReport.EVALUATION_STATUS))) {
            throw new NonRetryableEventException("evaluation.status must be complete" + where);
        }
        if (!(evaluation.get(DetailAnalysisReport.CRITERIA_SUMMARY) instanceof Map<?, ?> criteriaSummary)) {
            throw new NonRetryableEventException("evaluation.criteria_summary is required" + where);
        }
        for (String key : SkillCompetency.ASSESSMENT_CRITERIA_KEYS) {
            if (!(criteriaSummary.get(key) instanceof Map<?, ?> criterion)) {
                throw new NonRetryableEventException("evaluation.criteria_summary." + key + " is required" + where);
            }
            Object score = criterion.get(DetailAnalysisReport.CRITERION_SCORE);
            if (score != null && SkillCompetency.toScore(score) == null) {
                throw new NonRetryableEventException(
                        "evaluation.criteria_summary." + key + ".score must be null or an integer from 1 to 5" + where);
            }
        }
    }

    /** 지금 답변할 수 있는 질문인지 검사한다. 텍스트와 음성 답변이 같은 기준을 쓴다. */
    private void requireAnswerable(InterviewSession session, String questionCode, Integer sequence) {
        InterviewSessionStatus status = session.getSessionStatus();

        if (isAnswerClosed(status)) {
            throw new BusinessException(ErrorCode.INTERVIEW_ALREADY_COMPLETED);
        }
        if (status != InterviewSessionStatus.QUESTION_READY) {
            throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_READY);
        }

        InterviewTurnDTO target = session.getTranscript().stream()
                .filter(Objects::nonNull)
                .filter(turn -> Objects.equals(turn.questionCode(), questionCode)
                        && Objects.equals(turn.sequence(), sequence))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "답변 대상 질문을 찾을 수 없습니다."));

        if (target.answer() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "이미 답변한 질문입니다.");
        }
    }

    private boolean isAnswerClosed(InterviewSessionStatus status) {
        return status == InterviewSessionStatus.FINISHED
                || status == InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED
                || status == InterviewSessionStatus.TRANSCRIPT_SAVED
                || status == InterviewSessionStatus.REPORT_REQUESTED
                || status == InterviewSessionStatus.REPORT_COMPLETED
                || status == InterviewSessionStatus.FAILED;
    }

    /**
     * 이미 분석을 요청한(또는 처리 진행/완료) 상태인지 판정한다.
     * FINISHED(제출 대기)와 FAILED(제출한 적이 있으면 재제출 가능)는 포함하지 않는다.
     */
    private boolean isSubmitted(InterviewSessionStatus status) {
        return status == InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED
                || status == InterviewSessionStatus.TRANSCRIPT_SAVED
                || status == InterviewSessionStatus.REPORT_REQUESTED
                || status == InterviewSessionStatus.REPORT_COMPLETED;
    }

    private boolean isTranscriptAlreadyProcessed(InterviewSessionStatus status) {
        return status == InterviewSessionStatus.TRANSCRIPT_SAVED
                || status == InterviewSessionStatus.REPORT_REQUESTED
                || status == InterviewSessionStatus.REPORT_COMPLETED;
    }

    private String requireValidPostingPublicId(InterviewStartRequest request) {
        String postingPublicId = request == null ? null : request.postingPublicId();
        if (postingPublicId == null || !POSTING_PUBLIC_ID_PATTERN.matcher(postingPublicId).matches()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        return postingPublicId;
    }

    private boolean isEndQuestion(String questionCode) {
        return questionCode != null && questionCode.startsWith(END_QUESTION_PREFIX);
    }

    private String currentQuarter() {
        LocalDate today = LocalDate.now();
        int quarter = ((today.getMonthValue() - 1) / 3) + 1;
        return today.getYear() + "Q" + quarter;
    }

}
