package com.weiver.portfolio.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.portfolio.domain.ApplicationPortfolio;
import com.weiver.portfolio.dto.response.ApplicationPortfolioFileDTO;
import com.weiver.portfolio.dto.response.ApplicationPortfolioResponseDTO;
import com.weiver.portfolio.repository.ApplicationPortfolioRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

@Slf4j
@Service
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class ApplicationPortfolioService {

    private final ApplicantJobPostingService postingService;
    private final PostingEditLockService editLock;
    private final ApplicationPortfolioRepository repository;
    private final PostingDocumentSubmissionRepository submissions;
    private final S3Service storage;
    private final TransactionTemplate writes;

    public ApplicationPortfolioService(ApplicantJobPostingService postingService, PostingEditLockService editLock,
                                       ApplicationPortfolioRepository repository,
                                       PostingDocumentSubmissionRepository submissions, S3Service storage,
                                       PlatformTransactionManager transactionManager) {
        this.postingService = postingService;
        this.editLock = editLock;
        this.repository = repository;
        this.submissions = submissions;
        this.storage = storage;
        this.writes = new TransactionTemplate(transactionManager);
    }

    public ApplicationPortfolioResponseDTO get(String applicantPublicId, String postingPublicId) {
        ApplicationPortfolio portfolio = requirePortfolio(requirePosting(applicantPublicId, postingPublicId));
        return new ApplicationPortfolioResponseDTO(portfolio.getPublicId(), portfolio.getTitle(),
                portfolio.getFileName(), MediaType.APPLICATION_PDF_VALUE, portfolio.getFileSize(),
                storage.getPresignedUrl(portfolio.getFileKey()));
    }

    /**
     * 호출자의 트랜잭션에 참여한다. 서류 제출처럼 공고 행을 잠근 트랜잭션에서 부를 때 커넥션을 하나 더 빌리지 않게 한다.
     * S3를 호출하지 않고 저장된 위치만 해석한다.
     */
    @Transactional(readOnly = true)
    public Optional<ApplicationPortfolioFileDTO> findFile(String applicantPublicId, String postingPublicId) {
        Long postingId = requirePosting(applicantPublicId, postingPublicId);
        return repository.findByJobPosting_JobPostingId(postingId).map(portfolio -> {
            var location = storage.resolveObjectLocation(portfolio.getFileKey())
                    .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR));
            return new ApplicationPortfolioFileDTO(portfolio.getPublicId(), location, portfolio.getFileName(),
                    MediaType.APPLICATION_PDF_VALUE, portfolio.getFileSize());
        });
    }

    public void create(String applicantPublicId, String postingPublicId, String title, MultipartFile file) {
        Long postingId = requirePosting(applicantPublicId, postingPublicId);
        rejectDuplicate(postingId);
        String newKey = upload(file);
        write(newKey, () -> {
            ApplicantJobPosting posting = lockOwnedPosting(applicantPublicId, postingPublicId);
            rejectDuplicate(posting.getJobPostingId());
            repository.save(ApplicationPortfolio.builder().jobPosting(posting).title(title)
                    .fileName(file.getOriginalFilename()).fileSize(file.getSize()).fileKey(newKey).build());
            return null;
        });
    }

    public void update(String applicantPublicId, String postingPublicId, String title, MultipartFile file) {
        if (title == null && file == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        requirePortfolio(requirePosting(applicantPublicId, postingPublicId));
        String newKey = file == null ? null : upload(file);
        String previousKey = write(newKey, () -> {
            ApplicantJobPosting posting = lockOwnedPosting(applicantPublicId, postingPublicId);
            ApplicationPortfolio portfolio = requirePortfolio(posting.getJobPostingId());
            if (title != null) {
                portfolio.rename(title);
            }
            if (newKey == null) {
                return null;
            }
            String keyToRemove = releasableKey(posting.getJobPostingId(), portfolio.getFileKey());
            portfolio.replaceFile(file.getOriginalFilename(), file.getSize(), newKey);
            return keyToRemove;
        });
        deleteIfPresent(previousKey);
    }

    public void delete(String applicantPublicId, String postingPublicId) {
        String previousKey = write(null, () -> {
            ApplicantJobPosting posting = lockOwnedPosting(applicantPublicId, postingPublicId);
            ApplicationPortfolio portfolio = requirePortfolio(posting.getJobPostingId());
            repository.delete(portfolio);
            return releasableKey(posting.getJobPostingId(), portfolio.getFileKey());
        });
        deleteIfPresent(previousKey);
    }

    private String upload(MultipartFile file) {
        if (file.isEmpty()) {
            throw new BusinessException(ErrorCode.PORTFOLIO_INVALID_FILE_TYPE);
        }
        PortfolioFileValidator.validate(file);
        return storage.privateUpload(file, "portfolios", MediaType.APPLICATION_PDF_VALUE);
    }

    private Long requirePosting(String applicantPublicId, String postingPublicId) {
        return postingService.requireOwnedPosting(applicantPublicId, postingPublicId).getJobPostingId();
    }

    /**
     * 쓰기 트랜잭션 안에서 공고 행을 잠그고 분석 진행 중·서류 분석 완료면 거부한다. 거부로 롤백되면 이미 올린 새 객체는
     * {@link #write}가 지운다.
     */
    private ApplicantJobPosting lockOwnedPosting(String applicantPublicId, String postingPublicId) {
        Long postingId = requirePosting(applicantPublicId, postingPublicId);
        ApplicantJobPosting posting = repository.lockPosting(postingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
        editLock.requireDocumentsEditable(posting);
        return posting;
    }

    /**
     * 교체·삭제로 떼어 낸 파일 중 지워도 되는 키. 이 공고의 제출본이 참조하는 PDF는 AI가 제출 당시 파일을 읽을 수 있게
     * 남기고 null을 돌려준다. 공고 행 잠금 안에서 부르므로 같은 공고의 제출과 겹치지 않는다. 남긴 파일의 보존 기간과
     * 파기는 #216에서 정한다.
     */
    private String releasableKey(Long postingId, String fileKey) {
        String objectKey = storage.resolveObjectLocation(fileKey).map(S3ObjectLocation::key).orElse(null);
        if (objectKey != null && submissions.existsByJobPosting_JobPostingIdAndPortfolioFileKey(postingId, objectKey)) {
            return null;
        }
        return fileKey;
    }

    private void rejectDuplicate(Long postingId) {
        if (repository.existsByJobPosting_JobPostingId(postingId)) {
            throw new BusinessException(ErrorCode.PORTFOLIO_ALREADY_EXISTS);
        }
    }

    private ApplicationPortfolio requirePortfolio(Long postingId) {
        return repository.findByJobPosting_JobPostingId(postingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PORTFOLIO_NOT_FOUND));
    }

    private String write(String newKey, Supplier<String> update) {
        AtomicInteger completion = new AtomicInteger(TransactionSynchronization.STATUS_ROLLED_BACK);
        try {
            return writes.execute(status -> {
                completion.set(TransactionSynchronization.STATUS_UNKNOWN);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        completion.set(status);
                    }
                });
                String previousKey = update.get();
                // 제약 위반을 커밋 전에 드러내 확정 롤백으로 처리한다.
                repository.flush();
                return previousKey;
            });
        } catch (RuntimeException exception) {
            if (completion.get() == TransactionSynchronization.STATUS_ROLLED_BACK) {
                deleteIfPresent(newKey);
            } else if (newKey != null) {
                log.warn("포트폴리오 DB 반영 결과 확인 필요. object={}",
                        storage.resolveObjectLocation(newKey).orElse(null));
            }
            throw exception;
        }
    }

    private void deleteIfPresent(String fileKey) {
        if (fileKey != null) {
            storage.deleteFileQuietly(fileKey);
        }
    }
}
