package com.weiver.essay.controller;

import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.dto.response.ApplicantJobPostingEssayResponseDTO;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "구직자 공고별 자기소개서 API")
@RestController
@RequestMapping("/api/job-postings/{postingPublicId}/essay")
@RequiredArgsConstructor
public class ApplicantJobPostingEssayController {

    /** 공고별 서류 편집 잠금(#265) 거절 코드. */
    static final String DOCUMENT_LOCK_ERRORS = "\n\n- 409 `POSTING_ANALYSIS_IN_PROGRESS`(공고 분석 진행 중) "
            + "/ 409 `POSTING_DOCUMENTS_LOCKED`(서류 분석이 완료된 공고)";

    private final ApplicantJobPostingEssayService service;

    @GetMapping
    @Operation(summary = "공고별 자기소개서 조회")
    public ResponseEntity<ApiResponse<ApplicantJobPostingEssayResponseDTO>> get(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(service.get(requireApplicant(principal), postingPublicId)));
    }

    @PutMapping("/draft")
    @Operation(summary = "자기소개서 임시저장", description = "문항 배열 전체를 순서대로 저장합니다. 미완성 문항과 답변도 저장할 수 있습니다." + DOCUMENT_LOCK_ERRORS)
    public ResponseEntity<ApiResponse<ApplicantJobPostingEssayResponseDTO>> saveDraft(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @Valid @RequestBody ApplicantJobPostingEssayRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(service.saveDraft(requireApplicant(principal), postingPublicId, request)));
    }

    @PutMapping
    @Operation(summary = "자기소개서 최종 저장", description = "모든 문항과 답변이 필요하며 답변은 문항당 최대 1,500자입니다." + DOCUMENT_LOCK_ERRORS)
    public ResponseEntity<ApiResponse<ApplicantJobPostingEssayResponseDTO>> saveFinal(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @Valid @RequestBody ApplicantJobPostingEssayRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(service.saveFinal(requireApplicant(principal), postingPublicId, request)));
    }

    private String requireApplicant(AuthenticatedPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return principal.publicId();
    }
}
