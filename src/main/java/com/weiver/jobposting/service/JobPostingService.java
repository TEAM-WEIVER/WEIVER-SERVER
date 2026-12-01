package com.weiver.jobposting.service;

import com.weiver.company.repository.CompanyRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.domain.EmailTemplate;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.dto.request.JobPostingRequestDTO;
import com.weiver.jobposting.dto.request.JobPostingUpdateDTO;
import com.weiver.jobposting.dto.response.JobPostingPageResponseDTO;
import com.weiver.jobposting.dto.response.JobPostingResponseDTO;
import com.weiver.jobposting.dto.response.JobPostingsDetails;
import com.weiver.jobposting.repository.EmailTemplateRepository;
import com.weiver.jobposting.repository.JobPostingRepository;
import com.weiver.jobposting.type.JobPostingStatus;
import com.weiver.notification.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Slf4j
@Transactional
@RequiredArgsConstructor
public class JobPostingService {

    private static final int MAX_JOB_POSTING_PAGE_SIZE = 100;

    private final EmailTemplateRepository emailTemplateRepository;
    private final NotificationRepository notificationRepository;
    private final JobPostingRepository jobPostingRepository;
    private final CompanyRepository companyRepository;
    private final S3Service s3Service;
    private final JobPostingWriteService jobPostingWriteService;

    /**
     * 기업 공고 통합 생성 API
     *
     * <p>진입 메서드는 트랜잭션을 열지 않는다(NOT_SUPPORTED). S3 업로드는 트랜잭션 밖에서 하고,
     * DB 쓰기는 {@link JobPostingWriteService}의 짧은 트랜잭션으로 처리한다.
     * */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void saveJobPosting(Boolean isTemp, String publicId, JobPostingRequestDTO requestDTO,
                               MultipartFile bannerImage){

        // 업로드 전에 회사를 확인해, 실패할 요청의 배너가 S3에 남지 않게 한다.
        if (!companyRepository.existsByPublicId(publicId)) {
            throw new BusinessException(ErrorCode.COMPANY_NOT_FOUND);
        }

        String bannerImageUrl = null;
        if (bannerImage != null && !bannerImage.isEmpty()) {
            bannerImageUrl = s3Service.publicUpload(bannerImage, "email-banners");
        }

        try {
            jobPostingWriteService.createJobPosting(publicId, requestDTO, Boolean.TRUE.equals(isTemp), bannerImageUrl);
        } catch (RuntimeException e) {
            // DB 저장이 실패하면 방금 올린 배너를 지운다. 이 정리가 실패해도 원래 예외를 그대로 던진다.
            deleteUnreferencedBanner(bannerImageUrl);
            throw e;
        }
    }

    /**
     * 기업 공고 통합 수정 API
     *
     * <p>새 배너 업로드 → DB 반영(짧은 트랜잭션, 커밋) → 교체·삭제된 기존 배너 삭제 순서로 처리한다.
     * DB 반영이 실패해도 기존 배너는 남아 있으므로 DB가 가리키는 파일이 사라지지 않는다.
     * */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void updateJobPosting(Long jdId, String publicId, JobPostingUpdateDTO updateDTO,
                                 MultipartFile bannerImage){

        // 업로드 전에 공고 존재와 수정 권한을 확인해, 실패할 요청의 배너가 S3에 남지 않게 한다.
        jobPostingWriteService.verifyUpdatable(jdId, publicId);

        // 삭제 플래그가 있으면 새 배너는 쓰지 않으므로 올리지 않는다.
        String newBannerUrl = null;
        if (!Boolean.TRUE.equals(updateDTO.isEmailBannerDeleted()) && bannerImage != null && !bannerImage.isEmpty()) {
            newBannerUrl = s3Service.publicUpload(bannerImage, "email-banners");
        }

        String replacedBannerUrl;
        try {
            replacedBannerUrl = jobPostingWriteService.updateJobPosting(jdId, publicId, updateDTO, newBannerUrl);
        } catch (RuntimeException e) {
            // DB 반영이 실패하면 방금 올린 배너만 지운다. 기존 배너는 DB가 계속 가리키므로 남긴다.
            deleteUnreferencedBanner(newBannerUrl);
            throw e;
        }

        // DB 반영이 커밋된 뒤 기존 배너를 지운다. 삭제가 실패해도 수정은 이미 반영됐으므로 성공으로 응답한다.
        if (replacedBannerUrl != null) {
            s3Service.deleteFileQuietly(replacedBannerUrl);
        }
    }
    
    /**
     * 기업 공고 조회 API
     * */
    @Transactional(readOnly = true)
    public JobPostingPageResponseDTO searchJobPostingsList(String publicId, JobPostingStatus status, int page, int size){
        if (page < 0 || size < 1 || size > MAX_JOB_POSTING_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "page는 0 이상, size는 1 이상 100 이하여야 합니다.");
        }
        Pageable pageable = PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, "createTime", "jdId"));

        Slice<JobPosting> jobPostingSlice;
        if (status != null) {
            jobPostingSlice = jobPostingRepository.findByCompany_PublicIdAndStatus(publicId, status, pageable);
        } else {
            jobPostingSlice = jobPostingRepository.findByCompany_PublicId(publicId, pageable);
        }

        List<Long> jdIds = jobPostingSlice.getContent().stream()
                .map(JobPosting::getJdId)
                .toList();

        Map<Long, Long> newApplicantCountMap;

        if (!jdIds.isEmpty()) {
            List<Object[]> counts = notificationRepository.countNewApplicantsByJdIds(jdIds);
            newApplicantCountMap = counts.stream()
                    .collect(Collectors.toMap(
                            row -> ((Number) row[0]).longValue(),
                            row -> ((Number) row[1]).longValue()
                    ));
        } else {
            newApplicantCountMap = Map.of();
        }

        List<JobPostingsDetails> detailsList = jobPostingSlice.getContent().stream()
                .map(jobPosting -> {
                    long newApplicantCount = newApplicantCountMap.getOrDefault(jobPosting.getJdId(), 0L); // 새로운 지원자가 없으면 0
                    return JobPostingsDetails.of(jobPosting, newApplicantCount);
                })
                .toList();

        return JobPostingPageResponseDTO.of(jobPostingSlice, detailsList);
    }

    @Transactional(readOnly = true)
    public JobPostingResponseDTO searchJobPosting(String publicId, Long jdId){
        EmailTemplate emailTemplate = emailTemplateRepository.findWithJobPostingByJdId(jdId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMAIL_NOT_FOUND));

        JobPosting jobPosting = emailTemplate.getJobPosting();

        if (!jobPosting.getCompany().getPublicId().equals(publicId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "해당 공고를 열람할 권한이 없습니다.");
        }

        return JobPostingResponseDTO.of(jobPosting, emailTemplate);
    }

    @Transactional
    public void deleteJobPosting(Long jdId, String publicId){
        JobPosting jobPosting = jobPostingRepository.findById(jdId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));

        if (!jobPosting.getCompany().getPublicId().equals(publicId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "공고 삭제 권한이 없습니다.");
        }

        jobPostingRepository.delete(jobPosting);
    }

    /**
     * 쓰기 서비스가 예외를 던져도 DB 커밋은 이미 끝났을 수 있다(커밋 뒤 JD 분석 이벤트 발행 실패, 커밋 결과 불확실 등).
     * 그래서 DB가 새 배너를 참조하지 않는 것이 확인될 때만 지운다. 확인하지 못하면 지우지 않는다
     * (DB가 가리키는 파일이 사라지는 것보다 고아 파일이 남는 편이 낫다).
     */
    private void deleteUnreferencedBanner(String bannerUrl) {
        if (bannerUrl == null) {
            return;
        }

        boolean referenced;
        try {
            referenced = emailTemplateRepository.existsByEmailBannerUrl(bannerUrl);
        } catch (RuntimeException checkFailure) {
            log.warn("배너 참조 여부를 확인하지 못해 삭제하지 않음, 수동 정리 필요: {}",
                    s3Service.resolveObjectLocation(bannerUrl).orElse(null));
            return;
        }

        if (!referenced) {
            s3Service.deleteFileQuietly(bannerUrl);
        }
    }
}
