package com.weiver.portfolio.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.portfolio.dto.request.ApplicationPortfolioTitleRequestDTO;
import com.weiver.portfolio.dto.response.ApplicationPortfolioResponseDTO;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;

@RestController
@RequiredArgsConstructor
@Tag(name = "지원 공고 포트폴리오 API")
@RequestMapping("/api/job-postings/{postingPublicId}/portfolio")
public class ApplicationPortfolioController {

    private final ApplicationPortfolioService service;

    @GetMapping
    @Operation(summary = "공고별 포트폴리오와 임시 다운로드 링크 조회")
    public ResponseEntity<ApiResponse<ApplicationPortfolioResponseDTO>> get(
            @PathVariable String postingPublicId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(service.get(requireApplicant(principal), postingPublicId)));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "공고별 PDF 포트폴리오 최초 등록")
    public ResponseEntity<ApiResponse<Void>> create(
            @PathVariable String postingPublicId,
            @Valid @RequestPart("requestDTO") ApplicationPortfolioTitleRequestDTO request,
            @RequestPart("portfolio") MultipartFile file,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal) {
        service.create(requireApplicant(principal), postingPublicId, request.title(), file);
        return ResponseEntity.created(URI.create("/api/job-postings/" + postingPublicId + "/portfolio"))
                .body(ApiResponse.created(null, "포트폴리오가 등록되었습니다."));
    }

    @PatchMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "포트폴리오 제목 수정 또는 PDF 교체")
    public ResponseEntity<ApiResponse<Void>> update(
            @PathVariable String postingPublicId,
            @Valid @RequestPart(name = "requestDTO", required = false) ApplicationPortfolioTitleRequestDTO request,
            @RequestPart(name = "portfolio", required = false) MultipartFile file,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal) {
        service.update(requireApplicant(principal), postingPublicId, request == null ? null : request.title(), file);
        return ResponseEntity.ok(ApiResponse.success("포트폴리오가 수정되었습니다."));
    }

    @DeleteMapping
    @Operation(summary = "공고별 포트폴리오 삭제")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String postingPublicId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal) {
        service.delete(requireApplicant(principal), postingPublicId);
        return ResponseEntity.ok(ApiResponse.success("포트폴리오가 삭제되었습니다."));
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
