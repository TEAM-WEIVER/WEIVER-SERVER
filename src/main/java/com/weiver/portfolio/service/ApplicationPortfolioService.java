package com.weiver.portfolio.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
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
    private final ApplicationPortfolioRepository repository;
    private final S3Service storage;
    private final TransactionTemplate writes;

    public ApplicationPortfolioService(ApplicantJobPostingService postingService,
                                       ApplicationPortfolioRepository repository, S3Service storage,
                                       PlatformTransactionManager transactionManager) {
        this.postingService = postingService;
        this.repository = repository;
        this.storage = storage;
        this.writes = new TransactionTemplate(transactionManager);
    }

    public ApplicationPortfolioResponseDTO get(String applicantPublicId, String postingPublicId) {
        ApplicationPortfolio portfolio = requirePortfolio(requirePosting(applicantPublicId, postingPublicId));
        return new ApplicationPortfolioResponseDTO(portfolio.getPublicId(), portfolio.getTitle(),
                portfolio.getFileName(), MediaType.APPLICATION_PDF_VALUE, portfolio.getFileSize(),
                storage.getPresignedUrl(portfolio.getFileKey()));
    }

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
            String keyToRemove = portfolio.getFileKey();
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
            return portfolio.getFileKey();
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

    private ApplicantJobPosting lockOwnedPosting(String applicantPublicId, String postingPublicId) {
        Long postingId = requirePosting(applicantPublicId, postingPublicId);
        return repository.lockPosting(postingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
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
