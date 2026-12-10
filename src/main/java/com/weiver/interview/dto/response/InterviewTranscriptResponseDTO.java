package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.interview.domain.InterviewSession;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Schema(description = "면접 스크립트. 질문 코드 접두어로 기술 면접과 컬처 면접을 나눈다.")
public record InterviewTranscriptResponseDTO(
        @Schema(description = "면접 세션 ID", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("interview_session_id")
        UUID interviewSessionId,

        @Schema(description = "기술 면접 문답(질문 코드가 S_로 시작). 저장된 순서 그대로다")
        @JsonProperty("skill")
        List<InterviewTurnDTO> skill,

        @Schema(description = "컬처 면접 문답(질문 코드가 C_로 시작). 저장된 순서 그대로다")
        @JsonProperty("culture")
        List<InterviewTurnDTO> culture
) {
    private static final String SKILL_QUESTION_PREFIX = "S_";
    private static final String CULTURE_QUESTION_PREFIX = "C_";

    public static InterviewTranscriptResponseDTO from(InterviewSession session) {
        List<InterviewTurnDTO> turns = session.getTranscript();
        return new InterviewTranscriptResponseDTO(
                session.getInterviewSessionId(),
                filterByPrefix(turns, SKILL_QUESTION_PREFIX),
                filterByPrefix(turns, CULTURE_QUESTION_PREFIX));
    }

    private static List<InterviewTurnDTO> filterByPrefix(List<InterviewTurnDTO> turns, String prefix) {
        return turns.stream()
                .filter(Objects::nonNull)
                .filter(turn -> turn.questionCode() != null && turn.questionCode().startsWith(prefix))
                .toList();
    }
}
