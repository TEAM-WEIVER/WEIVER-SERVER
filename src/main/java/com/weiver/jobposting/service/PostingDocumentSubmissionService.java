package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.service.ResumeService;
import com.weiver.essay.domain.ApplicationEssayItem;
import com.weiver.essay.service.ApplicantJobPostingEssayService;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.dto.response.PostingDocumentSubmitResponseDTO;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.type.PostingDocumentSubmitStatus;
import com.weiver.portfolio.dto.response.ApplicationPortfolioFileDTO;
import com.weiver.portfolio.service.ApplicationPortfolioService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 공고별 지원 서류를 제출본으로 확정한다. '포트폴리오 저장 및 완료'(제출)와 '분석하기'(#265)가 쓴다.
 *
 * <p>공고 행을 잠근 뒤 같은 공고의 이력서·최종 자기소개서·PDF를 읽는다. 세 서류의 쓰기 경로도 같은 공고 행을 잠그므로
 * 제출본에는 한 시점의 서류만 담긴다. 직전 제출본과 서류가 같으면 새 버전을 만들지 않는다. 이력서와 최종 자기소개서는
 * 필수이고 PDF는 선택이다. 제출은 분석을 요청하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class PostingDocumentSubmissionService {

    static final String MISSING_RESUME = "RESUME";
    static final String MISSING_ESSAY_FINAL = "ESSAY_FINAL";

    private final ApplicantJobPostingService postingService;
    private final ResumeService resumeService;
    private final ApplicantJobPostingEssayService essayService;
    private final ApplicationPortfolioService portfolioService;
    private final PostingDocumentSnapshotService snapshotService;
    private final PostingDocumentSubmissionRepository submissionRepository;

    /** 분석 진행 중이거나 서류 분석이 완료된 공고는 409로 거부한다. 분석은 '분석하기'에서만 요청한다. */
    @Transactional
    public PostingDocumentSubmitResponseDTO submit(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = postingService.requireOwnedPostingForDocumentEdit(applicantPublicId, postingPublicId);
        Confirmed confirmed = confirmDocuments(posting, applicantPublicId, postingPublicId);
        return new PostingDocumentSubmitResponseDTO(posting.getPublicId(),
                confirmed.submission().getSubmissionVersion(), confirmed.changed(),
                PostingDocumentSubmitStatus.NOT_REQUESTED);
    }

    /**
     * 잠근 공고의 현재 서류를 제출본으로 확정해 돌려준다. 직전 제출본과 같으면 그 제출본을 돌려준다.
     * 서류가 빠지면 POSTING_DOCUMENTS_INCOMPLETE로 거부한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostingDocumentSubmission confirm(ApplicantJobPosting lockedPosting, String applicantPublicId,
                                             String postingPublicId) {
        return confirmDocuments(lockedPosting, applicantPublicId, postingPublicId).submission();
    }

    private record Confirmed(PostingDocumentSubmission submission, boolean changed) {
    }

    private Confirmed confirmDocuments(ApplicantJobPosting posting, String applicantPublicId, String postingPublicId) {
        PostingDocumentSnapshot snapshot = collectDocuments(posting, applicantPublicId, postingPublicId);
        Map<String, Object> document = snapshotService.toDocument(snapshot);
        String contentHash = snapshotService.contentHash(document);

        Optional<PostingDocumentSubmission> latest =
                submissionRepository.findTopByJobPosting_JobPostingIdOrderBySubmissionVersionDesc(posting.getJobPostingId());
        if (latest.isPresent() && latest.get().hasSameContent(contentHash)) {
            return new Confirmed(latest.get(), false);
        }

        int version = latest.map(PostingDocumentSubmission::nextVersion).orElse(1);
        PostingDocumentSubmission submission = submissionRepository.saveAndFlush(PostingDocumentSubmission.submit(
                posting, version, document, contentHash, snapshot.portfolioObjectKey(), OffsetDateTime.now()));
        return new Confirmed(submission, true);
    }

    /** 필수 서류를 모두 확인한 뒤 빠진 것을 한 번에 알린다. 서류가 빠지면 409로 거부하고 아무것도 저장하지 않는다. */
    private PostingDocumentSnapshot collectDocuments(ApplicantJobPosting posting, String applicantPublicId,
                                                     String postingPublicId) {
        List<String> missing = new ArrayList<>();
        Resume resume = resumeService.findApplicationResume(posting).orElse(null);
        if (resume == null) {
            missing.add(MISSING_RESUME);
        }
        List<ApplicationEssayItem> essay = essayService.findFinalItems(applicantPublicId, postingPublicId)
                .filter(items -> !items.isEmpty())
                .orElse(null);
        if (essay == null) {
            missing.add(MISSING_ESSAY_FINAL);
        }
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.POSTING_DOCUMENTS_INCOMPLETE,
                    ErrorCode.POSTING_DOCUMENTS_INCOMPLETE.defaultMessage + " missing=" + String.join(",", missing));
        }
        // PDF는 선택이다. 없으면 제출본의 portfolio가 null이다.
        ApplicationPortfolioFileDTO portfolio = portfolioService.findFile(applicantPublicId, postingPublicId)
                .orElse(null);
        return snapshotService.assemble(resume, essay, portfolio);
    }
}
