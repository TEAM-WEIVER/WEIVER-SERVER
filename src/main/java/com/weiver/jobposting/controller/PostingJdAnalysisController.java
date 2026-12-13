package com.weiver.jobposting.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.response.PostingJdAnalysisResponseDTO;
import com.weiver.jobposting.service.PostingJdAnalysisService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PostingJdAnalysisController {

    private final PostingJdAnalysisService service;

    @Operation(summary = "내 지원 공고의 현재 JD 분석 상태와 결과 조회")
    @GetMapping("/api/job-postings/{postingPublicId:" + ApplicantJobPostingController.PUBLIC_ID_PATTERN + "}/jd-analysis")
    public ResponseEntity<ApiResponse<PostingJdAnalysisResponseDTO>> get(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(
                service.get(ApplicantJobPostingController.requireApplicant(principal), postingPublicId)));
    }
}
