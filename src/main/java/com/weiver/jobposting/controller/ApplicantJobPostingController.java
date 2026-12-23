package com.weiver.jobposting.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingCreatedResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingNoteResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingUpdatedResponseDTO;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;

@Tag(name = "구직자 지원 공고 API")
@RestController
@RequestMapping("/api/job-postings")
@RequiredArgsConstructor
public class ApplicantJobPostingController {

    static final String PUBLIC_ID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private final ApplicantJobPostingService service;

    @Operation(summary = "지원 공고 등록")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ApplicantJobPostingCreatedResponseDTO>> create(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @RequestBody @Valid ApplicantJobPostingRequestDTO request) {
        ApplicantJobPostingCreatedResponseDTO response = service.create(requireApplicant(principal), request);
        return ResponseEntity.created(URI.create("/api/job-postings/" + response.postingPublicId()))
                .body(ApiResponse.created(response, "지원 공고가 등록되었습니다."));
    }

    @Operation(summary = "내 지원 공고 수정",
            description = "생략한 항목은 유지하고 URL만 null로 삭제할 수 있습니다. "
                    + "회사명·포지션명·본문이 변경되면 JD 버전이 한 번 증가합니다. 수정은 AI 분석을 요청하지 않습니다.\n\n"
                    + "- 409 `POSTING_JD_LOCKED`(JD 분석이 완료된 공고. 서류 분석이 진행 중이어도 이 코드가 우선) "
                    + "/ 409 `POSTING_ANALYSIS_IN_PROGRESS`(JD 분석 진행 중)")
    @PatchMapping(value = "/{postingPublicId:" + PUBLIC_ID_PATTERN + "}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ApplicantJobPostingUpdatedResponseDTO>> update(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid ApplicantJobPostingUpdateRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(
                service.update(requireApplicant(principal), postingPublicId, request)));
    }

    @Operation(summary = "내 지원 공고 목록")
    @GetMapping
    public ResponseEntity<ApiResponse<List<ApplicantJobPostingResponseDTO>>> list(
            @AuthenticationPrincipal AuthenticatedPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(service.list(requireApplicant(principal))));
    }

    @Operation(summary = "내 지원 공고 상세", description = "역량 리포트 화면에서도 쓰므로 삭제한 공고도 조회할 수 있다.")
    @GetMapping("/{postingPublicId:" + PUBLIC_ID_PATTERN + "}")
    public ResponseEntity<ApiResponse<ApplicantJobPostingResponseDTO>> detail(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(service.detail(requireApplicant(principal), postingPublicId)));
    }

    @Operation(summary = "내 지원 공고 삭제",
            description = "공고를 숨김 처리한다. 이후 공고 목록에서 빠지고, 수정·서류 쓰기·분석·면접 시작에서는 없는 공고로 답한다. "
                    + "역량 리포트 화면이 쓰는 조회(리포트·스크립트·면접 목록·공고 상세·공고별 이력서)와 노트는 계속 쓸 수 있다. "
                    + "되살리는 기능은 없다.\n\n"
                    + "- 답변 도중 나간 면접이나 제출하지 않은 면접이 있어도 삭제할 수 있다.\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) "
                    + "/ 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고, 이미 삭제한 공고) "
                    + "/ 409 `POSTING_ANALYSIS_IN_PROGRESS`(JD·서류 분석 진행 중) "
                    + "/ 409 `POSTING_INTERVIEW_IN_PROGRESS`(면접 질문·스크립트 저장·리포트의 AI 응답 대기 중)")
    @DeleteMapping("/{postingPublicId:" + PUBLIC_ID_PATTERN + "}")
    public ResponseEntity<ApiResponse<Void>> delete(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        service.delete(requireApplicant(principal), postingPublicId);
        return ResponseEntity.ok(ApiResponse.success("지원 공고가 삭제되었습니다."));
    }

    @Operation(summary = "내 지원 공고 노트 조회",
            description = "역량 리포트 화면의 Note에 쓰는 공고 단위 메모다. 삭제한 공고도 쓸 수 있다. 저장한 노트가 없으면 `note`가 null이다.\n\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고)")
    @GetMapping("/{postingPublicId:" + PUBLIC_ID_PATTERN + "}/note")
    public ResponseEntity<ApiResponse<ApplicantJobPostingNoteResponseDTO>> getNote(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(service.getNote(requireApplicant(principal), postingPublicId)));
    }

    @Operation(summary = "내 지원 공고 노트 저장",
            description = "노트를 통째로 바꾼다. 삭제한 공고도 쓸 수 있다. `note`가 null이거나 공백뿐이면 노트를 비운다. 최대 1000자다.\n\n"
                    + "- 400 `VALIDATION_FAILED`(1000자 초과) / 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) "
                    + "/ 404 `JOB_POSTING_NOT_FOUND`(없거나 타인 공고)")
    @PutMapping(value = "/{postingPublicId:" + PUBLIC_ID_PATTERN + "}/note", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ApplicantJobPostingNoteResponseDTO>> updateNote(
            @AuthenticationPrincipal AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid ApplicantJobPostingNoteRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(
                service.updateNote(requireApplicant(principal), postingPublicId, request)));
    }

    static String requireApplicant(AuthenticatedPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return principal.publicId();
    }
}
