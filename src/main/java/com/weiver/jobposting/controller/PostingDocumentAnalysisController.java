package com.weiver.jobposting.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.response.PostingDocumentAnalysisResponseDTO;
import com.weiver.jobposting.service.InterviewReadinessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "구직자 지원 공고 API")
@RequiredArgsConstructor
public class PostingDocumentAnalysisController {

    private final InterviewReadinessService service;

    @Operation(summary = "내 지원 공고의 분석 진행 상태와 면접 가능 여부 조회",
            description = "공고마다 JD와 서류 분석은 각각 최초 성공 1회만 인정하며, 성공한 뒤 공고·서류를 바꿔도 결과는 "
                    + "그대로다. 진행 상태(analysisStatus), 다시 시도 가능 여부(retryable), 면접 가능 여부"
                    + "(interviewAvailable), 면접을 시작할 수 없을 때의 안내(guidance)만 돌려주고 분석 상세 결과는 "
                    + "내보내지 않는다. 공고 내용이 부족하면 analysisStatus=JD_FAILED, "
                    + "guidance=JD_CONTENT_INSUFFICIENT이고, 공고를 고쳐 다시 분석할 수 있다. "
                    + "조회만 하며 분석을 요청하지 않는다.",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "조회 성공"),
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED"),
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "FORBIDDEN"),
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                            description = "JOB_POSTING_NOT_FOUND")
            })
    @GetMapping("/api/job-postings/{postingPublicId:" + ApplicantJobPostingController.PUBLIC_ID_PATTERN
            + "}/documents/analysis")
    public ResponseEntity<ApiResponse<PostingDocumentAnalysisResponseDTO>> get(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(PostingDocumentAnalysisResponseDTO.from(
                service.evaluate(ApplicantJobPostingController.requireApplicant(principal), postingPublicId))));
    }
}
