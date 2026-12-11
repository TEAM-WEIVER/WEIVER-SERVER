package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.domain.ApplicantJobPosting;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "지원 공고 노트")
public record ApplicantJobPostingNoteResponseDTO(
        @Schema(description = "노트 내용. 저장한 노트가 없으면 null", nullable = true)
        String note
) {
    public static ApplicantJobPostingNoteResponseDTO from(ApplicantJobPosting posting) {
        return new ApplicantJobPostingNoteResponseDTO(posting.getNote());
    }
}
