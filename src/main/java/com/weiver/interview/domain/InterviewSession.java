package com.weiver.interview.domain;

import com.weiver.applicant.domain.Applicant;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Entity
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "interview_sessions", indexes = @Index(
        name = "idx_interview_sessions_job_posting_created", columnList = "job_posting_id, create_time"))
public class InterviewSession extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "interview_id")
    private Long interviewId;

    @Builder.Default
    @Column(name = "interview_session_id", nullable = false, unique = true, updatable = false)
    private UUID interviewSessionId = UUID.randomUUID();

    @Version
    @Column(name = "version")
    private Long version;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "session_status", nullable = false, length = 50)
    private InterviewSessionStatus sessionStatus = InterviewSessionStatus.STARTED;

    @Column(name = "quarter", nullable = false, length = 10)
    private String quarter; // "2026Q1" 형식

    @Column(name = "current_sequence")
    private Integer currentSequence;

    @Column(name = "current_question_code", length = 30)
    private String currentQuestionCode;

    @Column(name = "current_question", columnDefinition = "TEXT")
    private String currentQuestion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Builder.Default
    @Column(name = "transcript", nullable = false, columnDefinition = "jsonb")
    private List<InterviewTurnDTO> transcript = new ArrayList<>();

    @Column(name = "question_requested_at")
    private LocalDateTime questionRequestedAt; // 마지막 질문 생성 요청 시각

    @Column(name = "transcript_save_requested_at")
    private LocalDateTime transcriptSaveRequestedAt; // 스크립트 저장 요청 시각

    @Column(name = "report_requested_at")
    private LocalDateTime reportRequestedAt; // 리포트 생성 요청 시각

    @Column(name = "video_url")
    private String videoUrl;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    /** 면접을 시작한 지원 공고. #234 이전에 만든 세션은 근거가 없어 NULL로 둔다(백필하지 않는다). */
    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_posting_id")
    private ApplicantJobPosting jobPosting;

    /**
     * 정보 업데이트 편의 메소드
     * */
    public void updateCurrentQuestion(Integer sequence, String questionCode, String question) {
        this.currentSequence = sequence;
        this.currentQuestionCode = questionCode;
        this.currentQuestion = question;
    }

    public void updateStatus(InterviewSessionStatus sessionStatus) {
        this.sessionStatus = sessionStatus;
    }

    /** 질문 생성 요청을 발행하며 WAITING_FOR_QUESTION으로 바꾼다. */
    public void markQuestionRequested() {
        this.sessionStatus = InterviewSessionStatus.WAITING_FOR_QUESTION;
        this.questionRequestedAt = LocalDateTime.now();
    }

    /** 스크립트 저장 요청을 발행하며 TRANSCRIPT_SAVE_REQUESTED로 바꾼다. */
    public void markTranscriptSaveRequested() {
        this.sessionStatus = InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED;
        this.transcriptSaveRequestedAt = LocalDateTime.now();
    }

    /** 리포트 생성 요청을 발행하며 REPORT_REQUESTED로 바꾼다. */
    public void markReportRequested() {
        this.sessionStatus = InterviewSessionStatus.REPORT_REQUESTED;
        this.reportRequestedAt = LocalDateTime.now();
    }

    public List<InterviewTurnDTO> getTranscript() {
        return transcript != null ? transcript : List.of();
    }

    public boolean appendQuestion(String questionCode, Integer sequence, String question) {
        List<InterviewTurnDTO> turns = new ArrayList<>(getTranscript());
        boolean duplicated = turns.stream()
                .anyMatch(turn -> matches(turn, questionCode, sequence));

        if (duplicated) {
            return false;
        }

        turns.add(InterviewTurnDTO.questionOnly(questionCode, sequence, question));
        this.transcript = turns;
        updateCurrentQuestion(sequence, questionCode, question);
        return true;
    }

    public InterviewTurnDTO updateAnswer(String questionCode, Integer sequence, String answer) {
        List<InterviewTurnDTO> turns = new ArrayList<>(getTranscript());

        for (int i = 0; i < turns.size(); i++) {
            InterviewTurnDTO turn = turns.get(i);
            if (matchesExactly(turn, questionCode, sequence)) {
                InterviewTurnDTO updated = turn.withAnswer(answer);
                turns.set(i, updated);
                this.transcript = turns;
                updateCurrentQuestion(updated.sequence(), updated.questionCode(), updated.question());
                return updated;
            }
        }

        return null;
    }

    private boolean matches(InterviewTurnDTO turn, String questionCode, Integer sequence) {
        if (turn == null) {
            return false;
        }

        return Objects.equals(turn.questionCode(), questionCode)
                && Objects.equals(turn.sequence(), sequence);
    }

    private boolean matchesExactly(InterviewTurnDTO turn, String questionCode, Integer sequence) {
        if (turn == null) {
            return false;
        }

        return Objects.equals(turn.questionCode(), questionCode)
                && Objects.equals(turn.sequence(), sequence);
    }
}
