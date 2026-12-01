package com.weiver.jobposting.service;

import com.weiver.company.domain.Company;
import com.weiver.company.repository.CompanyRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.EmailTemplate;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.dto.request.JobPostingRequestDTO;
import com.weiver.jobposting.dto.request.JobPostingUpdateDTO;
import com.weiver.jobposting.event.JobPostingEventService;
import com.weiver.jobposting.repository.EmailTemplateRepository;
import com.weiver.jobposting.repository.JobPostingRepository;
import com.weiver.jobposting.type.JobPostingStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 공고 생성·수정의 DB 쓰기만 짧은 트랜잭션으로 처리한다.
 *
 * <p>S3 업로드·삭제는 {@link JobPostingService}가 트랜잭션 밖에서 수행하고, 이 서비스에는 확정된 배너 URL만 넘긴다.
 * JD 분석 요청은 요청 상태를 이 트랜잭션 안에서 기록하고 실제 발행은 커밋 뒤로 미룬다.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class JobPostingWriteService {

    private final CompanyRepository companyRepository;
    private final JobPostingRepository jobPostingRepository;
    private final EmailTemplateRepository emailTemplateRepository;
    private final JobPostingEventService jobPostingEventService;

    public void createJobPosting(String publicId, JobPostingRequestDTO requestDTO, boolean temporary,
                                 String bannerImageUrl) {
        Company company = companyRepository.findByPublicId(publicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COMPANY_NOT_FOUND));

        JobPostingStatus status = temporary ? JobPostingStatus.DRAFT : JobPostingStatus.ACTIVE;
        JobPosting savedJobPosting = jobPostingRepository.save(requestDTO.toJobPosting(company, status));

        EmailTemplate emailTemplate = requestDTO.toEmailTemplate(savedJobPosting, bannerImageUrl);
        emailTemplateRepository.save(emailTemplate);

        if (!temporary) {
            jobPostingEventService.publishJdAnalysisRequested(savedJobPosting);
        }
    }

    /**
     * 공고가 있고 요청한 회사의 공고인지 확인한다. 새 배너를 올리기 전에 호출해 실패할 요청의 업로드를 막는다.
     * 소유 회사(LAZY) 확인에 트랜잭션이 필요해 조회 전용 트랜잭션으로 이 서비스에 둔다.
     * 실제 보증은 {@link #updateJobPosting}이 쓰기 트랜잭션 안에서 다시 확인한다.
     */
    @Transactional(readOnly = true)
    public void verifyUpdatable(Long jdId, String publicId) {
        getOwnedEmailTemplate(jdId, publicId);
    }

    /**
     * 공고와 이메일 템플릿을 수정한다.
     *
     * @param newBannerUrl 이번 요청으로 새로 올린 배너 URL. 새 배너가 없으면 null.
     *                     배너 삭제 플래그가 있는 요청에는 null을 넘겨야 한다(플래그가 이기므로 새 배너는 쓰이지 않는다).
     * @return 이번 수정으로 교체되거나 삭제되어, 커밋 뒤 S3에서 지워야 할 기존 배너 URL. 없으면 null
     */
    public String updateJobPosting(Long jdId, String publicId, JobPostingUpdateDTO updateDTO, String newBannerUrl) {
        EmailTemplate emailTemplate = getOwnedEmailTemplate(jdId, publicId);
        JobPosting jobPosting = emailTemplate.getJobPosting();

        boolean shouldRequestJdAnalysis = jobPosting.getStatus() == JobPostingStatus.ACTIVE
                && isJdAnalysisTargetChanged(jobPosting, updateDTO);

        String previousBannerUrl = emailTemplate.getEmailBannerUrl();
        String finalBannerUrl;
        if (Boolean.TRUE.equals(updateDTO.isEmailBannerDeleted())) {
            finalBannerUrl = null;
        } else if (newBannerUrl != null) {
            finalBannerUrl = newBannerUrl;
        } else {
            finalBannerUrl = previousBannerUrl;
        }

        jobPosting.updateJobPosting(updateDTO);
        emailTemplate.updateEmailTemplate(updateDTO, finalBannerUrl);

        if (shouldRequestJdAnalysis) {
            jobPostingEventService.publishJdAnalysisRequested(jobPosting);
        }

        boolean previousBannerReplaced = previousBannerUrl != null && !previousBannerUrl.equals(finalBannerUrl);
        return previousBannerReplaced ? previousBannerUrl : null;
    }

    private EmailTemplate getOwnedEmailTemplate(Long jdId, String publicId) {
        EmailTemplate emailTemplate = emailTemplateRepository.findWithJobPostingByJdId(jdId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMAIL_NOT_FOUND));

        if (!emailTemplate.getJobPosting().getCompany().getPublicId().equals(publicId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "공고 수정 권한이 없습니다.");
        }
        return emailTemplate;
    }

    private boolean isJdAnalysisTargetChanged(JobPosting jobPosting, JobPostingUpdateDTO updateDTO) {
        return !Objects.equals(jobPosting.getTitle(), updateDTO.title())
                || !Objects.equals(jobPosting.getJobCategory(), updateDTO.jobCategory())
                || !Objects.equals(jobPosting.getDetailedJob(), updateDTO.detailedJob())
                || !Objects.equals(jobPosting.getJobDescription(), updateDTO.jobDescription())
                || !Objects.equals(jobPosting.getRequirements(), updateDTO.requirements())
                || !Objects.equals(jobPosting.getQualifications(), updateDTO.qualifications())
                || !Objects.equals(jobPosting.getPreferredQualifications(), updateDTO.preferredQualifications())
                || !Objects.equals(jobPosting.getRequiredTech(), updateDTO.requiredTechs());
    }
}
