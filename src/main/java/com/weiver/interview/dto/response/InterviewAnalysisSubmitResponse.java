package com.weiver.interview.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "면접 분석 요청(면접 결과 제출) 응답")
public record InterviewAnalysisSubmitResponse(

        @Schema(description = "분석을 요청한 면접 세션 ID", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
        @JsonProperty("interview_session_id")
        UUID interviewSessionId,

        @Schema(description = "요청 직후 면접 세션 상태", example = "TRANSCRIPT_SAVE_REQUESTED")
        String status
) {
}
