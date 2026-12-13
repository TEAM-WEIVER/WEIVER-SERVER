package com.weiver.jobposting.dto.response;

import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.jobposting.domain.PostingJdResult;

public record PostingJdAnalysisResponseDTO(
        int jdVersion, String status, PostingJdAnalysis.JdStatus jdStatus, PostingJdResult result
) {
    public static PostingJdAnalysisResponseDTO from(PostingJdAnalysis analysis) {
        return new PostingJdAnalysisResponseDTO(analysis.getJdVersion(), analysis.getStatus().name(),
                analysis.getJdStatus(), analysis.getResult());
    }
}
