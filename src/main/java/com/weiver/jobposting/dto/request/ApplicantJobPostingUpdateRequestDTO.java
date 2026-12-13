package com.weiver.jobposting.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

public record ApplicantJobPostingUpdateRequestDTO(
        @Size(max = 255, message = "회사명은 255자 이하여야 합니다.") String companyName,
        @Size(max = 255, message = "포지션명은 255자 이하여야 합니다.") String positionName,
        String description,
        @Schema(nullable = true, description = "생략하면 유지, null이면 삭제")
        @URL(message = "공고 URL 형식이 올바르지 않습니다.") String url,
        @JsonIgnore boolean urlProvided
) {
    // 문자열 자동 변환을 피하고 생략과 명시적인 null을 구분한다.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ApplicantJobPostingUpdateRequestDTO from(JsonNode body) {
        return new ApplicantJobPostingUpdateRequestDTO(
                text(body.get("companyName")), text(body.get("positionName")), text(body.get("description")),
                body.hasNonNull("url") ? text(body.get("url")) : null, body.has("url"));
    }

    private static String text(JsonNode value) {
        if (value == null) {
            return null;
        }
        // 생략한 필드만 null로 유지하고, 잘못된 타입은 빈 값과 함께 검증에서 거절한다.
        return value.isTextual() ? value.textValue() : "";
    }

    @JsonIgnore
    @AssertTrue(message = "수정할 항목을 하나 이상 입력하고 각 항목에 유효한 문자열을 입력해주세요.")
    public boolean isValidUpdate() {
        return (companyName != null || positionName != null || description != null || urlProvided)
                && isValidText(companyName)
                && isValidText(positionName)
                && isValidText(description)
                && isValidText(url);
    }

    // PostgreSQL의 varchar와 text에는 NUL 문자를 저장할 수 없다.
    private static boolean isValidText(String value) {
        return value == null || (!value.isBlank() && value.indexOf('\0') < 0);
    }
}
