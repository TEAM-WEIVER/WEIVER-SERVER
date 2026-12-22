package com.weiver.jobposting.service;

import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckRequestedData;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * AI 결과 대조 외부 계약 확정 전 기본 구현체. 외부로 이벤트를 발행하거나 호출하지 않고 미연동 상태를 반환한다.
 */
@Component
@ConditionalOnMissingBean(PostingAnalysisStatusLookupClient.class)
public class NoOpPostingAnalysisStatusLookupClient implements PostingAnalysisStatusLookupClient {

    static final String NOT_CONFIGURED_REASON = "AI_STATUS_LOOKUP_CONTRACT_NOT_CONFIGURED";

    @Override
    public PostingAnalysisStatusCheckCompletedData lookup(PostingAnalysisStatusCheckRequestedData request) {
        return PostingAnalysisStatusCheckCompletedData.unavailable(
                request.originalEventId(), request.stage(), NOT_CONFIGURED_REASON);
    }
}
