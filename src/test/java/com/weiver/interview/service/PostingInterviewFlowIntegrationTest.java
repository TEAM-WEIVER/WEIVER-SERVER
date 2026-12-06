package com.weiver.interview.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.event.ApplicantAnalysisEventService;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.repository.ApplicantAnalysisSubmissionRepository;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantAnalysisSnapshotService;
import com.weiver.applicant.service.ApplicantAnalysisSubmissionService;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeScope;
import com.weiver.applicant.service.ResumeService;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.applicant.type.Status;
import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.metrics.AiRoundtripMetrics;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.request.InterviewAnswerSubmitRequest;
import com.weiver.interview.dto.request.InterviewStartRequest;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.event.dto.InterviewQuestionGeneratedData;
import com.weiver.interview.event.dto.InterviewQuestionRequestedData;
import com.weiver.interview.event.dto.InterviewReportCompletedData;
import com.weiver.interview.event.dto.InterviewTranscriptSavedData;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * V5: 실제 PostgreSQL과 실제 #230~#233 서비스로 공고별 면접 시작부터 세션별 리포트 조회까지 확인한다.
 *
 * <p>대역은 외부 경계뿐이다: S3(포트폴리오 파일), RabbitMQ 발행(DomainEventPublisher), STOMP 푸시
 * (SimpMessagingTemplate), 질문 TTS(InterviewQuestionVoiceService), 지원자 분석 요청 발행(ApplicantAnalysisEventService).
 * AI 서버 응답은 InterviewFlowService의 이벤트 처리 메서드를 직접 호출해 흉내 낸다.
 * 테스트 트랜잭션을 끄고 서비스 메서드마다 자기 트랜잭션으로 커밋한다.
 */
@Testcontainers
@DataJpaTest(properties = "weiver.applicant-analysis.deadline=PT1H")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        PostingInterviewFlowIntegrationTest.TestConfig.class,
        InterviewFlowService.class,
        InterviewHistoryService.class,
        ResumeService.class,
        ResumeItemService.class,
        ApplicantProvider.class,
        ApplicantJobPostingService.class,
        ApplicantJobPostingEssayService.class,
        ApplicationPortfolioService.class,
        ApplicantAnalysisSubmissionService.class,
        ApplicantAnalysisSnapshotService.class,
        CulturefitAxisService.class,
        AiRoundtripMetrics.class
})
class PostingInterviewFlowIntegrationTest {

    private static final Map<String, Double> CULTUREFIT = Map.of(
            "자기방향", 0.72, "자극", 0.55, "쾌락", 0.31, "성취", 0.84, "권력", 0.22,
            "안전", 0.61, "순응", 0.48, "전통", 0.35, "호의", 0.76, "보편주의", 0.69);

    @TestConfiguration
    @EnableJpaAuditing
    static class TestConfig {
        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManager em) {
            return new JPAQueryFactory(em);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @MockitoBean private S3Service s3Service;
    @MockitoBean private DomainEventPublisher domainEventPublisher;
    @MockitoBean private SimpMessagingTemplate messagingTemplate;
    @MockitoBean private InterviewQuestionVoiceService interviewQuestionVoiceService;
    @MockitoBean private ApplicantAnalysisEventService applicantAnalysisEventService;

    @Autowired private InterviewFlowService flow;
    @Autowired private InterviewHistoryService history;
    @Autowired private ApplicantJobPostingService postings;
    @Autowired private ResumeService resumes;
    @Autowired private ResumeItemService resumeItems;
    @Autowired private ApplicantJobPostingEssayService essays;
    @Autowired private ApplicationPortfolioService portfolios;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantAnalysisSubmissionRepository submissionRepository;
    @Autowired private TechnicalSkillReportRepository technicalSkillReportRepository;
    @Autowired private InterviewSessionRepository sessionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("V5: 같은 구직자의 공고 A(2회)·B(1회) 면접이 공고별로 저장·조회되고, 질문부터 리포트까지 각 세션이 자기 리포트만 돌려준다")
    void postingInterviewFlow_IsolatedPerPostingAndSession() {
        given(s3Service.privateUpload(any(), eq("portfolios"), anyString())).willReturn("portfolios/a.pdf");
        given(s3Service.resolveObjectLocation(anyString())).willAnswer(invocation ->
                Optional.of(new S3ObjectLocation("test-private", invocation.getArgument(0))));

        // given: 구직자와 공고 A·B, 공고 없는 기존 세션
        Applicant owner = applicantRepository.save(Applicant.builder().email("posting-owner@weiver.com").name("홍길동").build());
        Applicant other = applicantRepository.save(Applicant.builder().email("posting-other@weiver.com").build());
        String ownerId = owner.getPublicId();
        String postingA = postings.create(ownerId, postingRequest("회사 A")).postingPublicId();
        String postingB = postings.create(ownerId, postingRequest("회사 B")).postingPublicId();
        String postingWithoutResume = postings.create(ownerId, postingRequest("회사 C")).postingPublicId();
        InterviewSession legacy = sessionRepository.save(InterviewSession.builder()
                .applicant(owner).quarter("2026Q2").sessionStatus(InterviewSessionStatus.REPORT_COMPLETED).build());

        // 공고별 서류: A는 마스터 복사 후 수정, B는 EMPTY 후 다른 항목
        resumeItems.addEducation(ResumeScope.master(ownerId), education("마스터 대학교"));
        ResumeResponseDTO resumeA = resumes.createApplicationResume(ownerId, postingA, new ResumeCreateRequestDTO(ResumeSource.MASTER));
        resumeItems.updateEducation(ResumeScope.application(ownerId, postingA),
                resumeA.educations().get(0).educationId(), education("A용 대학원"));
        resumes.createApplicationResume(ownerId, postingB, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        resumeItems.addCertificate(ResumeScope.application(ownerId, postingB),
                new CertificateItemRequestDTO("B용 자격증", LocalDate.of(2025, 1, 1), null, null));
        // 공고별 자기소개서 최종본(A·B 서로 다름), 포트폴리오는 A에만
        essays.saveFinal(ownerId, postingA, essay("A 지원 동기"));
        essays.saveFinal(ownerId, postingB, essay("B 지원 동기"));
        portfolios.create(ownerId, postingA, "A 포트폴리오",
                new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.4 a".getBytes(StandardCharsets.US_ASCII)));

        Resume appResumeA = resumes.requireApplicationResume(ownerId, postingA);
        Resume appResumeB = resumes.requireApplicationResume(ownerId, postingB);
        assertThat(appResumeA.getResumeId()).isNotEqualTo(appResumeB.getResumeId());
        assertThat(resumes.getApplicationResume(ownerId, postingA).educations())
                .extracting(e -> e.schoolName()).containsExactly("A용 대학원");
        assertThat(resumes.getApplicationResume(ownerId, postingB).educations()).isEmpty();
        assertThat(resumes.getApplicationResume(ownerId, postingB).certificates())
                .extracting(c -> c.certificateName()).containsExactly("B용 자격증");
        assertThat(essays.findFinalItems(ownerId, postingA).orElseThrow().get(0).answer()).isEqualTo("A 지원 동기");
        assertThat(essays.findFinalItems(ownerId, postingB).orElseThrow().get(0).answer()).isEqualTo("B 지원 동기");
        assertThat(portfolios.findFile(ownerId, postingA)).isPresent();
        assertThat(portfolios.findFile(ownerId, postingB)).isEmpty();

        // 지원자 분석 COMPLETED와 기술 리포트 완료 상태 준비(현재 시작 조건, 지원자 단위)
        prepareCompletedApplicantAnalysis(owner);

        // when: A에서 2번, B에서 1번 시작
        UUID a1 = flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingA)).interviewSessionId();
        UUID a2 = flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingA)).interviewSessionId();
        UUID b1 = flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingB)).interviewSessionId();

        // then: 세션 job_posting_id와 공고별 목록
        assertThat(jobPostingIdOf(a1)).isEqualTo(postingIdOf(postingA));
        assertThat(jobPostingIdOf(a2)).isEqualTo(postingIdOf(postingA));
        assertThat(jobPostingIdOf(b1)).isEqualTo(postingIdOf(postingB));
        assertThat(jobPostingIdOf(legacy.getInterviewSessionId())).isNull();
        assertThat(history.listByPosting(ownerId, postingA)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                .containsExactlyInAnyOrder(a1, a2)
                .doesNotContain(legacy.getInterviewSessionId());
        assertThat(history.listByPosting(ownerId, postingB)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                .containsExactly(b1);
        assertThat(history.listByPosting(ownerId, postingWithoutResume)).isEmpty();
        InterviewSessionDetailResponseDTO legacyDetail = history.getDetail(ownerId, legacy.getInterviewSessionId());
        assertThat(legacyDetail.postingPublicId()).isNull();
        assertThat(legacyDetail.report()).isNull();

        // 이력서 없는 공고·타인 접근
        assertBusiness(() -> flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingWithoutResume)),
                ErrorCode.RESUME_NOT_FOUND);
        assertBusiness(() -> flow.startInterview(other.getPublicId(), new InterviewStartRequest("TECHNICAL", postingA)),
                ErrorCode.JOB_POSTING_NOT_FOUND);
        assertBusiness(() -> history.listByPosting(other.getPublicId(), postingA), ErrorCode.JOB_POSTING_NOT_FOUND);
        assertBusiness(() -> history.getDetail(other.getPublicId(), a1), ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        assertThat(sessionRepository.count()).isEqualTo(4);

        // R5 특성: A·B 세션의 질문 요청이 같은 지원자 단위 job·role을 쓰고 공고 식별자를 싣지 않는다
        List<InterviewQuestionRequestedData> firstQuestions = questionRequests();
        assertThat(firstQuestions).extracting(InterviewQuestionRequestedData::interviewSessionId).containsExactly(a1, a2, b1);
        assertThat(firstQuestions).extracting(InterviewQuestionRequestedData::job).containsOnly("DEVELOPER");
        assertThat(firstQuestions).extracting(InterviewQuestionRequestedData::role).containsOnly("BACKEND");

        // AI 회신 흉내: 질문 생성 → 답변 → 종료 질문
        Long applicantId = owner.getApplicantId();
        for (UUID sessionId : List.of(a1, a2, b1)) {
            flow.handleQuestionGenerated(new InterviewQuestionGeneratedData(applicantId, sessionId, "S_01_00", 1, "첫 질문"));
            flow.submitAnswer(sessionId, ownerId, new InterviewAnswerSubmitRequest("S_01_00", 1, "답변 " + sessionId));
            flow.handleQuestionGenerated(new InterviewQuestionGeneratedData(applicantId, sessionId, "E_01_00", 2, "종료"));
            assertThat(history.getDetail(ownerId, sessionId).status()).isEqualTo("FINISHED");
        }

        // 제출 뒤에도 같은 공고(A)·다른 공고(B)에서 새 면접을 바로 시작할 수 있고, 세션은 그 공고에 연결된다(#241)
        flow.requestAnalysis(a1, ownerId);
        UUID a3 = flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingA)).interviewSessionId();
        UUID b2 = flow.startInterview(ownerId, new InterviewStartRequest("TECHNICAL", postingB)).interviewSessionId();
        assertThat(jobPostingIdOf(a3)).isEqualTo(postingIdOf(postingA));
        assertThat(jobPostingIdOf(b2)).isEqualTo(postingIdOf(postingB));
        assertThat(history.listByPosting(ownerId, postingB)).extracting(InterviewSessionSummaryResponseDTO::interviewSessionId)
                .containsExactlyInAnyOrder(b1, b2);
        flow.requestAnalysis(a2, ownerId);
        flow.requestAnalysis(b1, ownerId);

        // 스크립트 저장 완료 → 세션마다 다른 평가로 리포트 완료
        Map<UUID, Integer> scores = Map.of(a1, 71, a2, 82, b1, 93);
        for (UUID sessionId : List.of(a1, a2, b1)) {
            flow.handleTranscriptSaved(new InterviewTranscriptSavedData(applicantId, sessionId, true));
            flow.handleReportCompleted(new InterviewReportCompletedData(applicantId, sessionId, "홍길동",
                    List.of("Spring"), List.of(), Map.of("overall_score", scores.get(sessionId)), CULTUREFIT, null));
        }

        // then: 각 상세가 자기 세션의 리포트만 돌려준다
        for (UUID sessionId : List.of(a1, a2, b1)) {
            InterviewSessionDetailResponseDTO detail = history.getDetail(ownerId, sessionId);
            assertThat(detail.status()).isEqualTo("REPORT_COMPLETED");
            assertThat(detail.report()).isNotNull();
            assertThat(((Number) detail.report().skillAnalysis().get("overall_score")).intValue())
                    .isEqualTo(scores.get(sessionId));
            assertThat(detail.report().cultureAnalysis()).containsKey("culture_axis");
        }
        assertThat(history.getDetail(ownerId, a1).postingPublicId()).isEqualTo(postingA);
        assertThat(history.getDetail(ownerId, b1).postingPublicId()).isEqualTo(postingB);
        assertThat(history.getDetail(ownerId, legacy.getInterviewSessionId()).report()).isNull();
        assertThat(history.listByPosting(ownerId, postingA))
                .extracting(InterviewSessionSummaryResponseDTO::interviewSessionId, InterviewSessionSummaryResponseDTO::status)
                .containsExactlyInAnyOrder(
                        tuple(a1, "REPORT_COMPLETED"),
                        tuple(a2, "REPORT_COMPLETED"),
                        tuple(a3, "WAITING_FOR_QUESTION"));
    }

    private void prepareCompletedApplicantAnalysis(Applicant owner) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Applicant managed = applicantRepository.findById(owner.getApplicantId()).orElseThrow();
            OffsetDateTime now = OffsetDateTime.now();
            ApplicantAnalysisSubmission submission = ApplicantAnalysisSubmission.request(
                    managed, 1, UUID.randomUUID().toString(), Map.of(), "hash", now, Duration.ofHours(1));
            submission.markCompleted(null, null, now);
            submissionRepository.save(submission);
            // 운영의 제출 트랜잭션과 같은 경로로 현재 제출 버전을 DB에 쓴다(필드는 updatable=false).
            applicantRepository.updateCurrentSubmissionVersion(managed.getApplicantId(), 1);
            managed.pointToSubmission(1);
            technicalSkillReportRepository.save(TechnicalSkillReport.builder()
                    .applicant(managed).job("DEVELOPER").role("BACKEND").skillTags(List.of("Java")).build());
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<InterviewQuestionRequestedData> questionRequests() {
        ArgumentCaptor<EventEnvelope> captor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(domainEventPublisher, atLeastOnce()).publishAfterCommit(captor.capture());
        return captor.getAllValues().stream()
                .filter(envelope -> envelope.eventType() == EventType.INTERVIEW_QUESTION_REQUESTED)
                .map(envelope -> (InterviewQuestionRequestedData) envelope.data())
                .toList();
    }

    private Long jobPostingIdOf(UUID sessionId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM interview_sessions WHERE interview_session_id = ?", Long.class, sessionId);
    }

    private Long postingIdOf(String postingPublicId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_posting_id FROM applicant_job_postings WHERE public_id = ?", Long.class, postingPublicId);
    }

    private void assertBusiness(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOf(BusinessException.class).extracting("code").isEqualTo(code);
    }

    private ApplicantJobPostingRequestDTO postingRequest(String companyName) {
        return new ApplicantJobPostingRequestDTO(companyName, "백엔드", companyName + " 공고 내용", null);
    }

    private EducationItemRequestDTO education(String schoolName) {
        return new EducationItemRequestDTO(Degree.BACHELOR, schoolName, "컴퓨터공학", null, null,
                YearMonth.of(2019, 3), YearMonth.of(2023, 2), Status.GRADUATED);
    }

    private ApplicantJobPostingEssayRequestDTO essay(String answer) {
        return new ApplicantJobPostingEssayRequestDTO(List.of(new ApplicantJobPostingEssayRequestDTO.Item("지원 동기", answer)));
    }
}
