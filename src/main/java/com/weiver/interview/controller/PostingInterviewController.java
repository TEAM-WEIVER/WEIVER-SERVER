package com.weiver.interview.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.service.InterviewHistoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Interview", description = "AI 면접 세션 REST API")
@RestController
@RequestMapping("/api/job-postings")
@RequiredArgsConstructor
public class PostingInterviewController {

    /** 지원 공고 공개 ID 경로 형식(#230 ApplicantJobPostingController와 같은 UUID 표기). */
    private static final String PUBLIC_ID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private final InterviewHistoryService interviewHistoryService;

    @Operation(
            summary = "공고별 면접 세션 목록",
            description = "내 지원 공고로 시작한 면접 세션을 최근 시작순으로 돌려준다. 세션이 없으면 빈 배열이다. "
                    + "역량 리포트의 회차 선택에 쓰므로 삭제한 공고도 조회할 수 있다.\n\n"
                    + "- `overall_score`: 그 세션 리포트의 기술핏 총점(0~100 척도, 실제 20~100). 리포트 상세의 `skill_fit.overall_score`와 같은 값. 리포트가 없거나 점수가 있는 기준이 없으면 null\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고)"
    )
    @GetMapping("/{postingPublicId:" + PUBLIC_ID_PATTERN + "}/interviews")
    public ResponseEntity<ApiResponse<List<InterviewSessionSummaryResponseDTO>>> listPostingInterviews(
            @Parameter(description = "지원 공고 공개 ID(UUID)") @PathVariable String postingPublicId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        String applicantPublicId = requireApplicant(principal);
        return ResponseEntity.ok(ApiResponse.success(
                interviewHistoryService.listByPosting(applicantPublicId, postingPublicId)));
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
