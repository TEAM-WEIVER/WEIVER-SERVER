package com.weiver.jobposting.service;

import com.weiver.jobposting.domain.PostingAnalysisAttempt.Stage;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.type.PostingAnalysisActionDecision;
import com.weiver.jobposting.type.PostingAnalysisDelayStatus;
import com.weiver.jobposting.type.PostingAnalysisFailureCause;

import java.time.OffsetDateTime;

/**
 * 공고별 분석 시작·재시도 자격, 기존 성공 JD 재사용 정보, 응답 지연 및 편집 잠금 상태(#207·#265 공통 계약).
 *
 * <p>확정 정책:
 * <ul>
 *   <li>분석 진행 중(응답 지연 포함)에는 공고와 지원 서류 모두 잠긴다.</li>
 *   <li>JD 최초 성공 후에는 공고가 잠긴다. AI가 INSUFFICIENT로 답한 공고는 JD 실패다.</li>
 *   <li>서류 최초 성공 후에는 지원 서류가 잠긴다.</li>
 *   <li>JD 실패 시 공고·서류 모두 편집 가능하고 JD부터 재시도한다.</li>
 *   <li>JD 성공 후 서류만 실패 시 공고 잠금은 유지하고 서류만 보완·재시도한다.</li>
 * </ul>
 */
public record PostingAnalysisEligibility(
        String postingPublicId,
        PostingAnalysisActionDecision decision,
        Stage targetStage,
        boolean postingLocked,
        boolean documentLocked,
        AcceptedJdSummary acceptedJd,
        String acceptedDocumentEventId,
        String activeAttemptEventId,
        OffsetDateTime activeAttemptRequestedAt,
        OffsetDateTime activeAttemptDeadlineAt,
        PostingAnalysisDelayStatus delayStatus,
        PostingAnalysisFailureCause lastFailureCause,
        String lastErrorStage,
        String lastErrorCode
) {

    /** 최초 성공으로 인정된 JD 분석 요약(서류 분석 재사용·참조용). */
    public record AcceptedJdSummary(
            Long jdAnalysisId,
            int jdVersion,
            String eventId,
            PostingJdAnalysis.JdStatus jdStatus
    ) {
    }

    public boolean allowed() {
        return decision.isAllowed();
    }

    public boolean reusesAcceptedJd() {
        return acceptedJd != null && targetStage == Stage.DOCUMENT;
    }
}
