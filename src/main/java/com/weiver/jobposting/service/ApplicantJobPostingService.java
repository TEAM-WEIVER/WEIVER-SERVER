package com.weiver.jobposting.service;

import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.dto.request.ApplicantJobPostingUpdateRequestDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingCreatedResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingNoteResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingResponseDTO;
import com.weiver.jobposting.dto.response.ApplicantJobPostingUpdatedResponseDTO;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ApplicantJobPostingService {

    private final ApplicantJobPostingRepository repository;

    private final ApplicantProvider applicantProvider;
    private final PostingEditLockService editLock;
    private final InterviewSessionRepository interviewSessions;

    @Transactional
    public ApplicantJobPostingCreatedResponseDTO create(String applicantPublicId, ApplicantJobPostingRequestDTO request) {
        // 분석은 '분석하기'(PostingAnalysisRequestService)에서만 요청한다(#265).
        ApplicantJobPosting posting = repository.save(
                request.toEntity(applicantProvider.findByPublicId(applicantPublicId)));
        return new ApplicantJobPostingCreatedResponseDTO(posting.getPublicId());
    }

    @Transactional
    public ApplicantJobPostingUpdatedResponseDTO update(
            String applicantPublicId, String postingPublicId, ApplicantJobPostingUpdateRequestDTO request) {
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        editLock.requirePostingEditable(posting);
        posting.update(
                request.companyName() == null ? posting.getCompanyName() : request.companyName(),
                request.positionName() == null ? posting.getPositionName() : request.positionName(),
                request.description() == null ? posting.getDescription() : request.description(),
                request.urlProvided() ? request.url() : posting.getUrl());
        return new ApplicantJobPostingUpdatedResponseDTO(posting.getPublicId(), posting.getJdVersion());
    }

    public List<ApplicantJobPostingResponseDTO> list(String applicantPublicId) {
        return repository.findAllByApplicant_PublicIdAndApplicant_DeletedFalseAndDeletedAtIsNullOrderByJobPostingIdDesc(
                        applicantPublicId)
                .stream()
                .map(ApplicantJobPostingResponseDTO::from)
                .toList();
    }

    /** 본인 공고 상세. 리포트 화면이 회사명·포지션을 여기서 읽으므로 삭제한 공고도 허용한다(#277). */
    public ApplicantJobPostingResponseDTO detail(String applicantPublicId, String postingPublicId) {
        return ApplicantJobPostingResponseDTO.from(
                requireOwnedPostingIncludingDeleted(applicantPublicId, postingPublicId));
    }

    /**
     * 본인 공고를 숨김 처리한다(#277). 행과 서류·분석·면접은 남아 역량 리포트는 계속 볼 수 있다.
     * 분석 회신을 기다리면 POSTING_ANALYSIS_IN_PROGRESS, 면접의 AI 회신을 기다리면 POSTING_INTERVIEW_IN_PROGRESS로 거부한다.
     * 답변 도중 나간 면접은 끝내는 기능이 없어 삭제를 막지 않는다(사용자 결정 2026-12-23).
     */
    @Transactional
    public void delete(String applicantPublicId, String postingPublicId) {
        // 공고 행을 잠가 분석 요청·면접 시작과 직렬화한다.
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        if (editLock.stateOf(posting).inProgress()) {
            throw new BusinessException(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        }
        if (interviewSessions.existsByJobPostingAndSessionStatusIn(posting, InterviewSessionStatus.AWAITING_AI)) {
            throw new BusinessException(ErrorCode.POSTING_INTERVIEW_IN_PROGRESS);
        }
        posting.delete(LocalDateTime.now());
    }

    /** 본인 공고의 노트. 저장한 노트가 없으면 note가 null이다. 리포트 화면에서 쓰므로 삭제한 공고도 허용한다. */
    public ApplicantJobPostingNoteResponseDTO getNote(String applicantPublicId, String postingPublicId) {
        return ApplicantJobPostingNoteResponseDTO.from(
                requireOwnedPostingIncludingDeleted(applicantPublicId, postingPublicId));
    }

    /** 본인 공고의 노트를 통째로 바꾼다. 비어 있으면 노트를 지운다. 리포트 화면에서 쓰므로 삭제한 공고도 허용한다. */
    @Transactional
    public ApplicantJobPostingNoteResponseDTO updateNote(
            String applicantPublicId, String postingPublicId, ApplicantJobPostingNoteRequestDTO request) {
        ApplicantJobPosting posting = repository.findOwnedForUpdate(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
        posting.updateNote(request.note());
        return ApplicantJobPostingNoteResponseDTO.from(posting);
    }

    /** 삭제하지 않은 본인 공고. 삭제한 공고는 없는 공고와 같게 답한다. */
    public ApplicantJobPosting requireOwnedPosting(String applicantPublicId, String postingPublicId) {
        return repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(postingPublicId, applicantPublicId)
                .filter(posting -> !posting.isDeleted())
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    /** 역량 리포트 화면용. 삭제한 공고도 돌려준다(#277). 새 작업을 시작하는 곳에는 쓰지 않는다. */
    public ApplicantJobPosting requireOwnedPostingIncludingDeleted(String applicantPublicId, String postingPublicId) {
        return repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(postingPublicId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ApplicantJobPosting requireOwnedPostingForUpdate(String applicantPublicId, String postingPublicId) {
        // 일반 조회로 먼저 읽으면 잠금 대기 전에 읽은 값이 영속성 컨텍스트에 남을 수 있다.
        return repository.findOwnedForUpdate(postingPublicId, applicantPublicId)
                .filter(posting -> !posting.isDeleted())
                .orElseThrow(() -> new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND));
    }

    /**
     * 공고별 지원 서류(이력서·자기소개서·제출) 쓰기용. 공고 행을 잠근 뒤 분석 상태로 편집 가능 여부를 검사하고 공고를 돌려준다.
     * 분석 진행 중이면 POSTING_ANALYSIS_IN_PROGRESS, 서류 분석 최초 성공이 있으면 POSTING_DOCUMENTS_LOCKED다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApplicantJobPosting requireOwnedPostingForDocumentEdit(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = requireOwnedPostingForUpdate(applicantPublicId, postingPublicId);
        editLock.requireDocumentsEditable(posting);
        return posting;
    }
}
