package com.weiver.jobposting.service;

import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckCompletedData;
import com.weiver.jobposting.event.dto.PostingAnalysisStatusCheckRequestedData;

/**
 * [동기 조회 전용] 지연된 분석 시도의 원 요청 event_id로 AI 처리 상태와 기존 결과를 대조하는 포트.
 *
 * <p>비동기 RabbitMQ 상태 조회와 별개로 동기 조회의 기본 빈은 {@link NoOpPostingAnalysisStatusLookupClient}로 동작하며,
 * 외부 메시지를 발행하지 않는다. 테스트에서는 격리된 테스트 대역을 주입해 전체 복구 흐름을 검증한다.
 */
public interface PostingAnalysisStatusLookupClient {

    PostingAnalysisStatusCheckCompletedData lookup(PostingAnalysisStatusCheckRequestedData request);
}
