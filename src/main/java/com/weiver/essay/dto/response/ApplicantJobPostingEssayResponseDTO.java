package com.weiver.essay.dto.response;

import com.weiver.essay.domain.ApplicantJobPostingEssay;
import com.weiver.essay.domain.ApplicationEssayItem;

import java.util.List;

public record ApplicantJobPostingEssayResponseDTO(
        Status status,
        boolean hasFinal,
        List<ApplicationEssayItem> items
) {
    public enum Status { EMPTY, DRAFT, FINAL }

    public static ApplicantJobPostingEssayResponseDTO empty() {
        return new ApplicantJobPostingEssayResponseDTO(Status.EMPTY, false, List.of());
    }

    public static ApplicantJobPostingEssayResponseDTO from(ApplicantJobPostingEssay essay) {
        if (essay.getDraftItems() != null) {
            return new ApplicantJobPostingEssayResponseDTO(
                    Status.DRAFT, essay.getFinalItems() != null, List.copyOf(essay.getDraftItems()));
        }
        return new ApplicantJobPostingEssayResponseDTO(Status.FINAL, true, List.copyOf(essay.getFinalItems()));
    }
}
