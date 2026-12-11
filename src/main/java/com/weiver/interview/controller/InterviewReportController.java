package com.weiver.interview.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.interview.dto.response.InterviewReportSummaryResponseDTO;
import com.weiver.interview.service.InterviewReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Interview", description = "AI 면접 세션 REST API")
@RestController
@RequestMapping("/api/interview-reports")
@RequiredArgsConstructor
public class InterviewReportController {

    private final InterviewReportService interviewReportService;

    @Operation(
            summary = "역량 리포트 목록",
            description = "리포트가 나온 면접 세션을 공고별로 묶어 돌려준다. 페이징과 검색 파라미터는 없다.\n\n"
                    + "- `interview_count`: 그 공고에서 리포트가 나온 세션 수\n"
                    + "- `latest_interview_session_id`: 리포트가 있는 세션 중 가장 최근에 시작한 세션. "
                    + "`GET /api/interviews/{interviewSessionId}/report`로 상세를 연다\n"
                    + "- 리포트가 하나도 없는 공고는 나오지 않는다. 리포트가 있는 면접을 가장 최근에 시작한 공고부터 나온다\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님)"
    )
    @GetMapping
    public ResponseEntity<ApiResponse<List<InterviewReportSummaryResponseDTO>>> listInterviewReports(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return ResponseEntity.ok(ApiResponse.success(interviewReportService.listReports(principal.publicId())));
    }
}
