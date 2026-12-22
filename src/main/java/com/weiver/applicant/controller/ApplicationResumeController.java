package com.weiver.applicant.controller;

import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.response.AwardDetailResponseDTO;
import com.weiver.applicant.dto.response.CertificateDetailResponseDTO;
import com.weiver.applicant.dto.response.EducationDetailResponseDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.dto.response.WorkExperienceDetailResponseDTO;
import com.weiver.applicant.service.ResumeItemService;
import com.weiver.applicant.service.ResumeScope;
import com.weiver.applicant.service.ResumeService;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 공고별 이력서 API. 공고가 없거나 남의 것이면 JOB_POSTING_NOT_FOUND(404), 공고별 이력서가 없으면 RESUME_NOT_FOUND(404)다.
 */
@Tag(name = "공고별 이력서 API", description = "지원 공고마다 1벌인 이력서의 생성·조회와 항목 한 칸 단위 추가·수정·삭제")
@RestController
@RequestMapping("/api/job-postings/{postingPublicId}/resume")
@RequiredArgsConstructor
public class ApplicationResumeController {

    /** 공고별 서류 편집 잠금(#265) 거절 코드. */
    static final String DOCUMENT_LOCK_ERRORS = "\n\n- 409 `POSTING_ANALYSIS_IN_PROGRESS`(공고 분석 진행 중) "
            + "/ 409 `POSTING_DOCUMENTS_LOCKED`(서류 분석이 완료된 공고)";

    private final ResumeService resumeService;
    private final ResumeItemService resumeItemService;

    @Operation(summary = "공고별 이력서 조회")
    @GetMapping
    public ResponseEntity<ApiResponse<ResumeResponseDTO>> getApplicationResume(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId) {
        return ResponseEntity.ok(ApiResponse.success(
                resumeService.getApplicationResume(requireApplicant(principal), postingPublicId)));
    }

    @Operation(summary = "공고별 이력서 생성",
            description = "source=EMPTY는 빈 이력서, source=MASTER는 마스터 이력서 항목을 복사합니다(마스터가 없으면 빈 이력서). "
                    + "이미 있으면 409 RESUME_ALREADY_EXISTS입니다." + DOCUMENT_LOCK_ERRORS)
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ResumeResponseDTO>> createApplicationResume(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid ResumeCreateRequestDTO request) {
        ResumeResponseDTO response =
                resumeService.createApplicationResume(requireApplicant(principal), postingPublicId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "공고별 이력서를 만들었습니다."));
    }

    @Operation(summary = "공고별 이력서 학력 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다." + DOCUMENT_LOCK_ERRORS)
    @PostMapping(value = "/educations", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<EducationDetailResponseDTO>> addEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid EducationItemRequestDTO request) {
        EducationDetailResponseDTO response = resumeItemService.addEducation(scope(principal, postingPublicId), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "학력 항목을 추가했습니다."));
    }

    @Operation(summary = "공고별 이력서 학력 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @PatchMapping(value = "/educations/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<EducationDetailResponseDTO>> updateEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId,
            @RequestBody @Valid EducationItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateEducation(scope(principal, postingPublicId), itemId, request)));
    }

    @Operation(summary = "공고별 이력서 학력 삭제", description = "다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @DeleteMapping("/educations/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId) {
        resumeItemService.deleteEducation(scope(principal, postingPublicId), itemId);
        return ResponseEntity.ok(ApiResponse.success("학력 항목을 삭제했습니다."));
    }

    @Operation(summary = "공고별 이력서 경력 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다." + DOCUMENT_LOCK_ERRORS)
    @PostMapping(value = "/experiences", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<WorkExperienceDetailResponseDTO>> addExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid WorkExperienceItemRequestDTO request) {
        WorkExperienceDetailResponseDTO response = resumeItemService.addExperience(scope(principal, postingPublicId), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "경력 항목을 추가했습니다."));
    }

    @Operation(summary = "공고별 이력서 경력 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @PatchMapping(value = "/experiences/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<WorkExperienceDetailResponseDTO>> updateExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId,
            @RequestBody @Valid WorkExperienceItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateExperience(scope(principal, postingPublicId), itemId, request)));
    }

    @Operation(summary = "공고별 이력서 경력 삭제", description = "다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @DeleteMapping("/experiences/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId) {
        resumeItemService.deleteExperience(scope(principal, postingPublicId), itemId);
        return ResponseEntity.ok(ApiResponse.success("경력 항목을 삭제했습니다."));
    }

    @Operation(summary = "공고별 이력서 자격증 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다." + DOCUMENT_LOCK_ERRORS)
    @PostMapping(value = "/certificates", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CertificateDetailResponseDTO>> addCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid CertificateItemRequestDTO request) {
        CertificateDetailResponseDTO response = resumeItemService.addCertificate(scope(principal, postingPublicId), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "자격증 항목을 추가했습니다."));
    }

    @Operation(summary = "공고별 이력서 자격증 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @PatchMapping(value = "/certificates/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CertificateDetailResponseDTO>> updateCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId,
            @RequestBody @Valid CertificateItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateCertificate(scope(principal, postingPublicId), itemId, request)));
    }

    @Operation(summary = "공고별 이력서 자격증 삭제", description = "다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @DeleteMapping("/certificates/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId) {
        resumeItemService.deleteCertificate(scope(principal, postingPublicId), itemId);
        return ResponseEntity.ok(ApiResponse.success("자격증 항목을 삭제했습니다."));
    }

    @Operation(summary = "공고별 이력서 수상 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다." + DOCUMENT_LOCK_ERRORS)
    @PostMapping(value = "/awards", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AwardDetailResponseDTO>> addAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @RequestBody @Valid AwardItemRequestDTO request) {
        AwardDetailResponseDTO response = resumeItemService.addAward(scope(principal, postingPublicId), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "수상 항목을 추가했습니다."));
    }

    @Operation(summary = "공고별 이력서 수상 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @PatchMapping(value = "/awards/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AwardDetailResponseDTO>> updateAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId,
            @RequestBody @Valid AwardItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateAward(scope(principal, postingPublicId), itemId, request)));
    }

    @Operation(summary = "공고별 이력서 수상 삭제", description = "다른 이력서 소속 항목이면 404입니다." + DOCUMENT_LOCK_ERRORS)
    @DeleteMapping("/awards/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable String postingPublicId,
            @PathVariable Long itemId) {
        resumeItemService.deleteAward(scope(principal, postingPublicId), itemId);
        return ResponseEntity.ok(ApiResponse.success("수상 항목을 삭제했습니다."));
    }

    private static ResumeScope scope(AuthenticatedPrincipal principal, String postingPublicId) {
        return ResumeScope.application(requireApplicant(principal), postingPublicId);
    }

    /** #230 공고 API와 같이 비인증은 401, 구직자가 아니면 403이다. */
    private static String requireApplicant(AuthenticatedPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return principal.publicId();
    }
}
