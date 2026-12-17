package com.weiver.jobposting.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.response.PostingAnalysisStartResponseDTO;
import com.weiver.jobposting.service.PostingAnalysisRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
public class PostingAnalysisRequestController {

    private final PostingAnalysisRequestService service;

    @Operation(summary = "공고 분석하기·다시 시도",
            description = "본문 없이 호출한다. 현재 공고별 이력서, 자기소개서 최종본, PDF(선택)를 제출본으로 확정하고 "
                    + "JD 최초 성공이 없으면 JD 분석을, 있으면 서류 분석을 요청한다. 실패한 단계는 같은 API로 다시 시도한다. "
                    + "202는 AI 분석 완료가 아니다. 진행 상태는 서류 분석 상태 조회로 확인한다. 분석이 진행 중이거나 "
                    + "완료된 뒤에는 공고·지원 서류 수정이 409로 거절된다.\n\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고) "
                    + "/ 409 `POSTING_DOCUMENTS_INCOMPLETE`(서류 누락, 메시지의 missing에 RESUME·ESSAY_FINAL) "
                    + "/ 409 `POSTING_ANALYSIS_IN_PROGRESS`(분석 진행 중) "
                    + "/ 409 `POSTING_ANALYSIS_ALREADY_COMPLETED`(서류 분석 완료) "
                    + "/ 409 `POSTING_ANALYSIS_NOT_AVAILABLE`(그 밖에 요청할 수 없는 상태)")
    @PostMapping("/{postingPublicId:" + ApplicantJobPostingController.PUBLIC_ID_PATTERN + "}/analysis")
    public ResponseEntity<ApiResponse<PostingAnalysisStartResponseDTO>> request(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        PostingAnalysisStartResponseDTO response =
                service.request(ApplicantJobPostingController.requireApplicant(principal), postingPublicId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(HttpStatus.ACCEPTED.value(), response, "분석을 요청했습니다."));
    }
}
