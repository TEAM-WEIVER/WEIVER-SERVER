package com.weiver.essay.dto.request;

import com.weiver.essay.domain.ApplicationEssayItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.List;

public record ApplicantJobPostingEssayRequestDTO(
        @NotNull(message = "문항 목록은 필수입니다.")
        List<@NotNull(message = "문항 항목은 null일 수 없습니다.") @Valid Item> items
) {
    private static final String STORABLE_TEXT = "[^\\x00\\p{Cs}]*";

    public List<ApplicationEssayItem> toItems() {
        return items.stream().map(item -> new ApplicationEssayItem(item.question(), item.answer())).toList();
    }

    public record Item(
            @Pattern(regexp = STORABLE_TEXT, message = "문항에 저장할 수 없는 문자가 포함되어 있습니다.") String question,
            @Pattern(regexp = STORABLE_TEXT, message = "답변에 저장할 수 없는 문자가 포함되어 있습니다.") String answer
    ) {
    }
}
