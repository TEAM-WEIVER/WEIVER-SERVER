package com.weiver.jobposting.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.response.PostingDocumentSubmitResponseDTO;
import com.weiver.jobposting.service.PostingDocumentSubmissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "구직자 지원 공고 API")
@RestController
@RequestMapping("/api/job-postings")
@RequiredArgsConstructor
public class PostingDocumentSubmissionController {

    private final PostingDocumentSubmissionService service;

    @Operation(summary = "공고별 지원 서류 최종 제출",
            description = "'포트폴리오 저장 및 완료'에서 본문 없이 호출한다. 공고별 이력서, 자기소개서 최종본, PDF(선택)를 "
                    + "제출본으로 확정한다. 직전 제출본과 서류가 같으면 같은 버전과 `changed=false`를 돌려준다. "
                    + "제출은 AI 분석을 요청하지 않는다(`analysisStatus=NOT_REQUESTED`). 분석은 "
                    + "`POST /api/job-postings/{postingPublicId}/analysis`로 요청한다.\n\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고) "
                    + "/ 409 `POSTING_DOCUMENTS_INCOMPLETE`(서류 누락, 메시지의 missing에 RESUME·ESSAY_FINAL) "
                    + "/ 409 `POSTING_ANALYSIS_IN_PROGRESS`(공고 분석 진행 중) "
                    + "/ 409 `POSTING_DOCUMENTS_LOCKED`(서류 분석이 완료된 공고)")
    @PostMapping("/{postingPublicId:" + ApplicantJobPostingController.PUBLIC_ID_PATTERN + "}/documents/submit")
    public ResponseEntity<ApiResponse<PostingDocumentSubmitResponseDTO>> submit(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        PostingDocumentSubmitResponseDTO response = service.submit(requireApplicant(principal), postingPublicId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(HttpStatus.ACCEPTED.value(), response, "지원 서류를 제출했습니다."));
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
