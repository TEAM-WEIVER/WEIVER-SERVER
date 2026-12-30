package com.weiver.interview.domain;

import com.weiver.interview.type.InterviewSessionStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InterviewSessionTest {

    @Test
    @DisplayName("질문 생성을 요청하면 WAITING_FOR_QUESTION 상태가 되고 질문 요청 시각이 기록된다")
    void markQuestionRequested_RecordsQuestionRequestedAt() {
        // given
        InterviewSession session = session(InterviewSessionStatus.STARTED);
        LocalDateTime before = LocalDateTime.now();

        // when
        session.markQuestionRequested();

        // then
        LocalDateTime after = LocalDateTime.now();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.WAITING_FOR_QUESTION);
        assertThat(session.getQuestionRequestedAt()).isNotNull();
        assertThat(session.getQuestionRequestedAt()).isBetween(before, after);
    }

    @Test
    @DisplayName("스크립트 저장을 요청하면 TRANSCRIPT_SAVE_REQUESTED 상태가 되고 저장 요청 시각이 기록된다")
    void markTranscriptSaveRequested_RecordsTranscriptSaveRequestedAt() {
        // given
        InterviewSession session = session(InterviewSessionStatus.FINISHED);
        LocalDateTime before = LocalDateTime.now();

        // when
        session.markTranscriptSaveRequested();

        // then
        LocalDateTime after = LocalDateTime.now();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.TRANSCRIPT_SAVE_REQUESTED);
        assertThat(session.getTranscriptSaveRequestedAt()).isNotNull();
        assertThat(session.getTranscriptSaveRequestedAt()).isBetween(before, after);
    }

    @Test
    @DisplayName("리포트 생성을 요청하면 REPORT_REQUESTED 상태가 되고 리포트 요청 시각이 기록된다")
    void markReportRequested_RecordsReportRequestedAt() {
        // given
        InterviewSession session = session(InterviewSessionStatus.TRANSCRIPT_SAVED);
        LocalDateTime before = LocalDateTime.now();

        // when
        session.markReportRequested();

        // then
        LocalDateTime after = LocalDateTime.now();
        assertThat(session.getSessionStatus()).isEqualTo(InterviewSessionStatus.REPORT_REQUESTED);
        assertThat(session.getReportRequestedAt()).isNotNull();
        assertThat(session.getReportRequestedAt()).isBetween(before, after);
    }

    @ParameterizedTest(name = "대기 {0}분, {1}번 요청 → {2}분")
    @CsvSource({"3|3|3,1,3", "3|3|3,3,3", "3|3,2,3", "3|6|12,1,3", "3|6|12,2,6", "3|6|12,3,12", "3|6|12,4,12"})
    @DisplayName("n번 요청한 세션은 대기 시간 목록의 n번째 시간이 지나야 재요청 대상이 되고, 목록보다 많이 요청했으면 마지막 시간을 쓴다")
    void isAiRequestOverdue_FollowsWaitList(String minutes, int attempts, int expectedMinutes) {
        // given
        List<Duration> waits = Arrays.stream(minutes.split("\\|")).map(Long::valueOf).map(Duration::ofMinutes).toList();
        LocalDateTime requestedAt = LocalDateTime.of(2026, 12, 25, 9, 0);
        InterviewSession session = InterviewSession.builder().quarter("2026Q4")
                .aiRequestAttempts(attempts).aiLastRequestedAt(requestedAt).build();

        // when & then
        LocalDateTime due = requestedAt.plusMinutes(expectedMinutes);
        assertThat(session.isAiRequestOverdue(waits, due.minusNanos(1))).isFalse();
        assertThat(session.isAiRequestOverdue(waits, due)).isTrue();
    }

    @Test
    @DisplayName("요청 기록이 없는 기존 세션은 1번 요청하고 이미 기다린 것으로 보고, 재요청하면 2번이 된다")
    void legacySession_IsOverdueAfterFirstRequest() {
        // given
        InterviewSession session = session(InterviewSessionStatus.WAITING_FOR_QUESTION);
        LocalDateTime now = LocalDateTime.now();
        assertThat(session.requestAttempts()).isEqualTo(1);
        assertThat(session.isAiRequestOverdue(List.of(Duration.ofDays(1)), now)).isTrue();

        // when
        session.markRerequested(now);

        // then
        assertThat(session.requestAttempts()).isEqualTo(2);
        assertThat(session.isAiRequestOverdue(List.of(Duration.ofDays(1)), now)).isFalse();
    }

    @Test
    @DisplayName("재요청은 최초 요청 시각을 바꾸지 않고, 다음 단계나 재제출로 넘어가면 횟수가 1로 돌아간다")
    void markRequested_ResetsAttemptsPerStage() {
        // given
        InterviewSession session = session(InterviewSessionStatus.STARTED);
        List<Runnable> stages = List.of(session::markQuestionRequested, session::markTranscriptSaveRequested,
                session::markReportRequested, session::markTranscriptSaveRequested);

        for (Runnable stage : stages) {
            // when
            stage.run();

            // then
            assertThat(session.getAiRequestAttempts()).isEqualTo(1);
            LocalDateTime firstRequestedAt = session.getAiLastRequestedAt();
            assertThat(firstRequestedAt).isEqualTo(switch (session.getSessionStatus()) {
                case WAITING_FOR_QUESTION -> session.getQuestionRequestedAt();
                case TRANSCRIPT_SAVE_REQUESTED -> session.getTranscriptSaveRequestedAt();
                default -> session.getReportRequestedAt();
            });

            // when
            InterviewSessionStatus status = session.getSessionStatus();
            session.markRerequested(firstRequestedAt.plusHours(1));

            // then
            assertThat(session.getSessionStatus()).isEqualTo(status);
            assertThat(session.getAiRequestAttempts()).isEqualTo(2);
            assertThat(session.getAiLastRequestedAt()).isEqualTo(firstRequestedAt.plusHours(1));
            assertThat(session.getQuestionRequestedAt()).isNotEqualTo(firstRequestedAt.plusHours(1));
            assertThat(session.getTranscriptSaveRequestedAt()).isNotEqualTo(firstRequestedAt.plusHours(1));
            assertThat(session.getReportRequestedAt()).isNotEqualTo(firstRequestedAt.plusHours(1));
        }
    }

    private InterviewSession session(InterviewSessionStatus status) {
        return InterviewSession.builder()
                .quarter("2026Q4")
                .sessionStatus(status)
                .build();
    }
}
