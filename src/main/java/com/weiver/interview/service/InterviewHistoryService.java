package com.weiver.interview.service;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionReportResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionSummaryResponseDTO;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 구직자가 자기 면접 세션을 다시 조회한다(공고별 목록, 세션 상세와 리포트).
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class InterviewHistoryService {

    private final ApplicantJobPostingService applicantJobPostingService;
    private final InterviewSessionRepository interviewSessionRepository;
    private final DetailAnalysisReportRepository detailAnalysisReportRepository;

    /**
     * 본인 공고를 확인한 뒤(404 JOB_POSTING_NOT_FOUND) 그 공고로 시작한 세션을 최근 시작순으로 돌려준다.
     * 역량 리포트의 회차 선택에 쓰므로 삭제한 공고도 허용한다(#277).
     * 리포트가 있는 세션에는 기술핏 총점(0~100, {@link DetailAnalysisReport#getOverallScorePercentage()})을 붙이고, 없으면 null이다.
     */
    public List<InterviewSessionSummaryResponseDTO> listByPosting(String applicantPublicId, String postingPublicId) {
        ApplicantJobPosting posting = applicantJobPostingService.requireOwnedPostingIncludingDeleted(
                applicantPublicId, postingPublicId);
        List<InterviewSession> sessions =
                interviewSessionRepository.findAllByJobPostingOrderByCreateTimeDescInterviewIdDesc(posting);
        if (sessions.isEmpty()) {
            return List.of();
        }

        Map<UUID, Integer> scoreBySessionId = new HashMap<>();
        for (DetailAnalysisReport report : detailAnalysisReportRepository.findAllByInterviewSession_JobPosting(posting)) {
            scoreBySessionId.put(report.getInterviewSession().getInterviewSessionId(), report.getOverallScorePercentage());
        }
        return sessions.stream()
                .map(session -> InterviewSessionSummaryResponseDTO.of(
                        session, scoreBySessionId.get(session.getInterviewSessionId())))
                .toList();
    }

    /**
     * 본인 세션 상세. 없거나 타인 세션이면 존재를 숨기고 404 INTERVIEW_SESSION_NOT_FOUND를 던진다.
     * 리포트는 해당 세션의 DetailAnalysisReport 행이 있을 때만 담고, 세션 상태로 리포트를 만들지 않는다.
     */
    public InterviewSessionDetailResponseDTO getDetail(String applicantPublicId, UUID interviewSessionId) {
        InterviewSession session = interviewSessionRepository
                .findByInterviewSessionIdAndApplicant_PublicId(interviewSessionId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
        InterviewSessionReportResponseDTO report = detailAnalysisReportRepository
                .findByInterviewSession_InterviewSessionId(interviewSessionId)
                .map(InterviewSessionReportResponseDTO::from)
                .orElse(null);
        return InterviewSessionDetailResponseDTO.of(session, report);
    }
}
