package com.weiver.jobposting.dto.request;

import com.weiver.applicant.domain.Applicant;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

public record ApplicantJobPostingRequestDTO(
        @NotBlank(message = "회사명은 필수입니다.")
        @Size(max = 255, message = "회사명은 255자 이하여야 합니다.") String companyName,
        @NotBlank(message = "포지션명은 필수입니다.")
        @Size(max = 255, message = "포지션명은 255자 이하여야 합니다.") String positionName,
        @NotBlank(message = "공고 내용은 필수입니다.") String description,
        @URL(message = "공고 URL 형식이 올바르지 않습니다.") String url
) {
    public ApplicantJobPosting toEntity(Applicant applicant) {
        return ApplicantJobPosting.builder()
                .applicant(applicant)
                .companyName(companyName)
                .positionName(positionName)
                .description(description)
                .url(url)
                .build();
    }
}
