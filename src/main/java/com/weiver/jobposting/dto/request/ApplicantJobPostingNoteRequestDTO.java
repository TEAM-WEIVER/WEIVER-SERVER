package com.weiver.jobposting.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(description = "지원 공고 노트 저장 요청")
public record ApplicantJobPostingNoteRequestDTO(
        @Schema(description = "노트 내용. null이거나 공백뿐이면 노트를 비운다", nullable = true, example = "2차 면접 전에 협업 경험 답변을 보완하기")
        @Size(max = 1000, message = "노트는 1000자 이하여야 합니다.") String note
) {
}
