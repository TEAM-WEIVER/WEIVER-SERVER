package com.weiver.essay.service;

import com.weiver.essay.domain.ApplicantJobPostingEssay;
import com.weiver.essay.domain.ApplicationEssayItem;
import com.weiver.essay.dto.request.ApplicantJobPostingEssayRequestDTO;
import com.weiver.essay.dto.response.ApplicantJobPostingEssayResponseDTO;
import com.weiver.essay.repository.ApplicantJobPostingEssayRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
@Transactional
@RequiredArgsConstructor
public class ApplicantJobPostingEssayService {

    private static final int MAX_ANSWER_LENGTH = 1_500;
    private static final Pattern WHITESPACE_ONLY = Pattern.compile("\\s*", Pattern.UNICODE_CHARACTER_CLASS);

    private final ApplicantJobPostingService postingService;
    private final ApplicantJobPostingEssayRepository essayRepository;

    @Transactional(readOnly = true)
    public ApplicantJobPostingEssayResponseDTO get(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = postingService.requireOwnedPosting(applicantPublicId, postingPublicId);
        return essayRepository.findByJobPosting_JobPostingId(posting.getJobPostingId())
                .map(ApplicantJobPostingEssayResponseDTO::from)
                .orElseGet(ApplicantJobPostingEssayResponseDTO::empty);
    }

    @Transactional(readOnly = true)
    public Optional<List<ApplicationEssayItem>> findFinalItems(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = postingService.requireOwnedPosting(applicantPublicId, postingPublicId);
        return essayRepository.findByJobPosting_JobPostingId(posting.getJobPostingId())
                .map(ApplicantJobPostingEssay::getFinalItems)
                .map(List::copyOf);
    }

    public ApplicantJobPostingEssayResponseDTO saveDraft(String applicantPublicId, String postingPublicId,
                                                        ApplicantJobPostingEssayRequestDTO request) {
        ApplicantJobPostingEssay essay = loadForWrite(applicantPublicId, postingPublicId);
        essay.saveDraft(request.toItems());
        return ApplicantJobPostingEssayResponseDTO.from(essayRepository.save(essay));
    }

    public ApplicantJobPostingEssayResponseDTO saveFinal(String applicantPublicId, String postingPublicId,
                                                        ApplicantJobPostingEssayRequestDTO request) {
        ApplicantJobPostingEssay essay = loadForWrite(applicantPublicId, postingPublicId);
        List<ApplicationEssayItem> items = request.toItems();
        validateFinal(items);
        essay.saveFinal(items);
        return ApplicantJobPostingEssayResponseDTO.from(essayRepository.save(essay));
    }

    private ApplicantJobPostingEssay loadForWrite(String applicantPublicId, String postingPublicId) {
        // 공고 행을 잠그고 분석 진행 중·서류 분석 완료면 거부한다(임시저장 포함).
        ApplicantJobPosting posting = postingService.requireOwnedPostingForDocumentEdit(applicantPublicId, postingPublicId);
        return essayRepository.findByJobPosting_JobPostingId(posting.getJobPostingId())
                .orElseGet(() -> ApplicantJobPostingEssay.builder().jobPosting(posting).build());
    }

    private void validateFinal(List<ApplicationEssayItem> items) {
        if (items.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        for (ApplicationEssayItem item : items) {
            String answer = item.answer();
            if (isBlank(item.question()) || isBlank(answer)) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED);
            }
            if (answer.codePointCount(0, answer.length()) > MAX_ANSWER_LENGTH) {
                throw new BusinessException(ErrorCode.ESSAY_ANSWER_TOO_LONG);
            }
        }
    }

    private boolean isBlank(String value) {
        return value == null || WHITESPACE_ONLY.matcher(value).matches();
    }
}
