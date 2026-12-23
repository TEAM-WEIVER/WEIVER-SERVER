package com.weiver.applicant.controller;

import com.weiver.applicant.dto.request.ResumeProgressRequestDTO;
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
 * 마스터 이력서 API. 마스터는 첫 항목 추가 때 만들어지며, 조회는 마스터가 없어도 빈 목록으로 답한다.
 */
@Tag(name = "마스터 이력서 API", description = "구직자 기본(마스터) 이력서의 조회와 항목 한 칸 단위 추가·수정·삭제")
@RestController
@RequestMapping("/api/resumes/master")
@RequiredArgsConstructor
public class MasterResumeController {

    private final ResumeService resumeService;
    private final ResumeItemService resumeItemService;

    @Operation(summary = "마스터 이력서 조회", description = "마스터가 아직 없으면 네 목록이 빈 응답을 돌려줍니다.")
    @GetMapping
    public ResponseEntity<ApiResponse<ResumeResponseDTO>> getMasterResume(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(resumeService.getMasterResume(requireApplicant(principal))));
    }

    @Operation(summary = "마스터 이력서 '해당 없음'·작성 완료 저장",
            description = "경력·자격증·수상의 '해당 없음'과 작성 완료를 통째로 저장하고 이력서 전체를 돌려줍니다. "
                    + "마스터가 없으면 만듭니다.\n\n"
                    + "- 항목을 추가하면 그 섹션의 '해당 없음'은 자동으로 false가 되고, 마지막 학력을 지우면 작성 완료가 false가 됩니다.\n"
                    + "- 400 `VALIDATION_FAILED`(값 누락) / 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) "
                    + "/ 409 `RESUME_SECTION_NOT_EMPTY`(항목이 있는 섹션을 '해당 없음'으로) "
                    + "/ 409 `RESUME_INCOMPLETE`(학력 없이 작성 완료)")
    @PutMapping(value = "/progress", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ResumeResponseDTO>> updateMasterProgress(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @RequestBody @Valid ResumeProgressRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(
                resumeService.updateMasterProgress(requireApplicant(principal), request)));
    }

    @Operation(summary = "마스터 이력서 학력 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다.")
    @PostMapping(value = "/educations", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<EducationDetailResponseDTO>> addEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @RequestBody @Valid EducationItemRequestDTO request) {
        EducationDetailResponseDTO response = resumeItemService.addEducation(scope(principal), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "학력 항목을 추가했습니다."));
    }

    @Operation(summary = "마스터 이력서 학력 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다.")
    @PatchMapping(value = "/educations/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<EducationDetailResponseDTO>> updateEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId,
            @RequestBody @Valid EducationItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateEducation(scope(principal), itemId, request)));
    }

    @Operation(summary = "마스터 이력서 학력 삭제", description = "다른 이력서 소속 항목이면 404입니다.")
    @DeleteMapping("/educations/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteEducation(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId) {
        resumeItemService.deleteEducation(scope(principal), itemId);
        return ResponseEntity.ok(ApiResponse.success("학력 항목을 삭제했습니다."));
    }

    @Operation(summary = "마스터 이력서 경력 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다.")
    @PostMapping(value = "/experiences", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<WorkExperienceDetailResponseDTO>> addExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @RequestBody @Valid WorkExperienceItemRequestDTO request) {
        WorkExperienceDetailResponseDTO response = resumeItemService.addExperience(scope(principal), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "경력 항목을 추가했습니다."));
    }

    @Operation(summary = "마스터 이력서 경력 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다.")
    @PatchMapping(value = "/experiences/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<WorkExperienceDetailResponseDTO>> updateExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId,
            @RequestBody @Valid WorkExperienceItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateExperience(scope(principal), itemId, request)));
    }

    @Operation(summary = "마스터 이력서 경력 삭제", description = "다른 이력서 소속 항목이면 404입니다.")
    @DeleteMapping("/experiences/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteExperience(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId) {
        resumeItemService.deleteExperience(scope(principal), itemId);
        return ResponseEntity.ok(ApiResponse.success("경력 항목을 삭제했습니다."));
    }

    @Operation(summary = "마스터 이력서 자격증 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다.")
    @PostMapping(value = "/certificates", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CertificateDetailResponseDTO>> addCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @RequestBody @Valid CertificateItemRequestDTO request) {
        CertificateDetailResponseDTO response = resumeItemService.addCertificate(scope(principal), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "자격증 항목을 추가했습니다."));
    }

    @Operation(summary = "마스터 이력서 자격증 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다.")
    @PatchMapping(value = "/certificates/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CertificateDetailResponseDTO>> updateCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId,
            @RequestBody @Valid CertificateItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateCertificate(scope(principal), itemId, request)));
    }

    @Operation(summary = "마스터 이력서 자격증 삭제", description = "다른 이력서 소속 항목이면 404입니다.")
    @DeleteMapping("/certificates/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteCertificate(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId) {
        resumeItemService.deleteCertificate(scope(principal), itemId);
        return ResponseEntity.ok(ApiResponse.success("자격증 항목을 삭제했습니다."));
    }

    @Operation(summary = "마스터 이력서 수상 추가", description = "한 칸을 저장합니다. 응답에 생성된 항목 ID가 담깁니다.")
    @PostMapping(value = "/awards", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AwardDetailResponseDTO>> addAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @RequestBody @Valid AwardItemRequestDTO request) {
        AwardDetailResponseDTO response = resumeItemService.addAward(scope(principal), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.created(response, "수상 항목을 추가했습니다."));
    }

    @Operation(summary = "마스터 이력서 수상 수정", description = "한 칸의 전체 값을 보냅니다. 다른 이력서 소속 항목이면 404입니다.")
    @PatchMapping(value = "/awards/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AwardDetailResponseDTO>> updateAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId,
            @RequestBody @Valid AwardItemRequestDTO request) {
        return ResponseEntity.ok(ApiResponse.success(resumeItemService.updateAward(scope(principal), itemId, request)));
    }

    @Operation(summary = "마스터 이력서 수상 삭제", description = "다른 이력서 소속 항목이면 404입니다.")
    @DeleteMapping("/awards/{itemId}")
    public ResponseEntity<ApiResponse<Void>> deleteAward(
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal,
            @PathVariable Long itemId) {
        resumeItemService.deleteAward(scope(principal), itemId);
        return ResponseEntity.ok(ApiResponse.success("수상 항목을 삭제했습니다."));
    }

    private static ResumeScope scope(AuthenticatedPrincipal principal) {
        return ResumeScope.master(requireApplicant(principal));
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
