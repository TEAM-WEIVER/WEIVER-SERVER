package com.weiver.interview.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "AI 면접 시작 요청")
public record InterviewStartRequest(
        @JsonProperty("interview_type")
        @Schema(description = "면접 유형. 현재 MVP에서는 저장하지 않고 세션 UUID로 면접 실행 단위를 구분합니다.", example = "TECHNICAL")
        String interviewType,

        @JsonProperty("posting_public_id")
        @Schema(description = "면접을 볼 내 지원 공고의 공개 ID(UUID). 서버가 본인 공고와 공고별 이력서를 확인한 뒤 세션에 연결합니다.",
                example = "0f8fad5b-d9cb-469f-a165-70867728950e")
        String postingPublicId
) {
}
