package com.weiver.interview.service;

import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.repository.DetailAnalysisReportRepository;
import com.weiver.analysis.repository.TechnicalSkillReportRepository;
import com.weiver.analysis.service.CulturefitAxisService;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewReportDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewReportSummaryResponseDTO;
import com.weiver.interview.dto.response.InterviewTranscriptResponseDTO;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 구직자가 자기 역량 리포트를 본다(공고별 목록, 세션별 상세, 면접 스크립트).
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class InterviewReportService {

    private final InterviewSessionRepository interviewSessionRepository;
    private final DetailAnalysisReportRepository detailAnalysisReportRepository;
    private final TechnicalSkillReportRepository technicalSkillReportRepository;
    private final CulturefitAxisService culturefitAxisService;

    /**
     * 리포트가 나온 세션을 공고별로 묶는다. 횟수는 리포트가 있는 세션 수이고, 이동할 세션은 그중 가장 최근에 시작한 세션이다.
     * 리포트가 하나도 없는 공고와 공고에 연결되지 않은 세션은 나오지 않는다. 목록은 리포트가 있는 면접을 가장 최근에 시작한 공고부터다.
     */
    public List<InterviewReportSummaryResponseDTO> listReports(String applicantPublicId) {
        // 리포지토리가 최근 면접 시작순으로 주므로, 공고마다 처음 만나는 리포트가 가장 최근 세션이다.
        Map<Long, List<DetailAnalysisReport>> reportsByPosting = new LinkedHashMap<>();
        for (DetailAnalysisReport report
                : detailAnalysisReportRepository.findAllWithPostingByApplicantPublicId(applicantPublicId)) {
            Long postingId = report.getInterviewSession().getJobPosting().getJobPostingId();
            reportsByPosting.computeIfAbsent(postingId, key -> new ArrayList<>()).add(report);
        }

        return reportsByPosting.values().stream()
                .map(reports -> {
                    InterviewSession latest = reports.get(0).getInterviewSession();
                    ApplicantJobPosting posting = latest.getJobPosting();
                    return InterviewReportSummaryResponseDTO.of(posting, reports.size(), latest.getInterviewSessionId());
                })
                .toList();
    }

    /**
     * 본인 세션의 리포트 상세. 없거나 타인 세션이면 404 INTERVIEW_SESSION_NOT_FOUND,
     * 리포트가 아직 없으면 404 DETAIL_ANALYSIS_REPORT_NOT_FOUND다.
     */
    public InterviewReportDetailResponseDTO getReport(String applicantPublicId, UUID interviewSessionId) {
        InterviewSession session = getOwnedSession(applicantPublicId, interviewSessionId);
        DetailAnalysisReport report = detailAnalysisReportRepository
                .findByInterviewSession_InterviewSessionId(interviewSessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DETAIL_ANALYSIS_REPORT_NOT_FOUND));
        // 기술스택 키워드는 세션별 저장이 없어 지원자 단위의 현재 값을 쓴다.
        List<String> skillTags = technicalSkillReportRepository.findByApplicant_PublicId(applicantPublicId)
                .map(TechnicalSkillReport::getSkillTags)
                .orElse(null);

        // 4축 점수는 저장된 culture_axis_scores 대신 10개 가치에서 다시 계산한다. 축 매핑이 바뀌기 전에
        // 저장된 리포트도 현재 매핑(CultureAxis)으로 축 점수와 하위 가치가 맞게 나가도록 하기 위해서다.
        Map<String, Object> cultureAnalysis = report.getCultureAnalysis();
        Map<String, Double> axisScores = cultureAnalysis == null ? null
                : culturefitAxisService.calculateAxisScoresFromStored(cultureAnalysis.get("extracted_culturefit"));

        return InterviewReportDetailResponseDTO.of(
                session, report, resolveCulturefitStyle(cultureAnalysis), axisScores, skillTags);
    }

    /** 본인 세션의 면접 스크립트. 없거나 타인 세션이면 404 INTERVIEW_SESSION_NOT_FOUND다. */
    public InterviewTranscriptResponseDTO getTranscript(String applicantPublicId, UUID interviewSessionId) {
        return InterviewTranscriptResponseDTO.from(getOwnedSession(applicantPublicId, interviewSessionId));
    }

    private InterviewSession getOwnedSession(String applicantPublicId, UUID interviewSessionId) {
        return interviewSessionRepository
                .findByInterviewSessionIdAndApplicant_PublicId(interviewSessionId, applicantPublicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
    }

    /**
     * 지원자 단위로 덮어쓰는 CultureReport 대신, 이 세션에 저장된 좌표(culture_axis)로 스타일을 판정한다.
     * 좌표가 없으면 null이다.
     */
    private CulturefitStyle resolveCulturefitStyle(Map<String, Object> cultureAnalysis) {
        if (cultureAnalysis == null || !(cultureAnalysis.get("culture_axis") instanceof Map<?, ?> axis)) {
            return null;
        }
        if (!(axis.get("x_axis") instanceof Number x) || !(axis.get("y_axis") instanceof Number y)) {
            return null;
        }
        return culturefitAxisService.resolveStyle(new CulturefitAxisService.AxisPoint(x.doubleValue(), y.doubleValue()));
    }
}
