package com.weiver.applicant.dto.response;

import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.type.ResumeType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "이력서(마스터 또는 공고별)와 네 항목 응답 DTO")
public record ResumeResponseDTO(

        @Schema(description = "이력서 유형 (MASTER, APPLICATION)", example = "APPLICATION")
        String resumeType,

        @Schema(description = "공고 공개 ID (마스터면 null)", example = "3f1c2a4e-0d3b-4c55-9a0e-5b7d8c9e1f20", nullable = true)
        String postingPublicId,

        @Schema(description = "학력 목록")
        List<EducationDetailResponseDTO> educations,

        @Schema(description = "경력 목록 (입사일 내림차순)")
        List<WorkExperienceDetailResponseDTO> workExperiences,

        @Schema(description = "자격증 목록")
        List<CertificateDetailResponseDTO> certificates,

        @Schema(description = "수상 목록")
        List<AwardDetailResponseDTO> awards,

        @Schema(description = "경력 '해당 없음' 선택 여부", example = "false")
        boolean noCareerHistory,

        @Schema(description = "자격증 '해당 없음' 선택 여부", example = "false")
        boolean noCertificateHistory,

        @Schema(description = "수상 '해당 없음' 선택 여부", example = "true")
        boolean noAwardHistory,

        @Schema(description = "작성 완료 여부. 마스터만 바꿀 수 있고 공고별 이력서는 항상 false", example = "true")
        boolean completed
) {
    public static ResumeResponseDTO of(Resume resume, List<Education> educations, List<WorkExperience> workExperiences,
                                       List<Certificate> certificates, List<Award> awards) {
        return new ResumeResponseDTO(
                resume.getResumeType().name(),
                resume.getJobPosting() != null ? resume.getJobPosting().getPublicId() : null,
                educations.stream().map(EducationDetailResponseDTO::from).toList(),
                workExperiences.stream().map(WorkExperienceDetailResponseDTO::fromResume).toList(),
                certificates.stream().map(CertificateDetailResponseDTO::from).toList(),
                awards.stream().map(AwardDetailResponseDTO::from).toList(),
                resume.isNoCareerHistory(),
                resume.isNoCertificateHistory(),
                resume.isNoAwardHistory(),
                resume.isCompleted()
        );
    }

    /** 마스터 이력서가 아직 없을 때의 응답. 행을 만들지 않는다. */
    public static ResumeResponseDTO emptyMaster() {
        return new ResumeResponseDTO(ResumeType.MASTER.name(), null, List.of(), List.of(), List.of(), List.of(),
                false, false, false, false);
    }
}
