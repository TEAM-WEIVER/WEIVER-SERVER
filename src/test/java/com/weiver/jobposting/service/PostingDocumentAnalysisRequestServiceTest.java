package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.global.event.publisher.DomainEventPublisher;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.repository.PostingDocumentAnalysisRepository;
import com.weiver.jobposting.repository.PostingDocumentSubmissionRepository;
import com.weiver.jobposting.repository.PostingJdAnalysisRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

/** '다시 시도'의 서류 재요청(#265): 다시 연 시도가 확정 제출본·현재 JD 버전과 맞을 때만 커밋 후 발행을 등록한다. */
class PostingDocumentAnalysisRequestServiceTest {

    private final PostingDocumentSnapshotService snapshotService = mock(PostingDocumentSnapshotService.class);
    private final DomainEventPublisher publisher = mock(DomainEventPublisher.class);
    private final PostingAnalysisAttemptService attemptService = mock(PostingAnalysisAttemptService.class);
    private final PostingAnalysisPublishHelper helper = new PostingAnalysisPublishHelper(publisher, attemptService);
    private final PostingDocumentAnalysisRequestService service = new PostingDocumentAnalysisRequestService(
            mock(PostingJdAnalysisRepository.class), mock(PostingDocumentSubmissionRepository.class),
            mock(PostingDocumentAnalysisRepository.class), snapshotService, helper,
            attemptService);
    private final ApplicantJobPosting posting = ApplicantJobPosting.builder().jobPostingId(10L).publicId("p")
            .jdVersion(2).applicant(Applicant.builder().applicantId(1L).build()).build();
    private final PostingDocumentSubmission submission = mock(PostingDocumentSubmission.class);

    @BeforeEach
    void setUp() {
        given(submission.getSubmissionVersion()).willReturn(3);
        given(snapshotService.fromDocument(any())).willReturn(
                new PostingDocumentSnapshot(List.of(), List.of(), List.of(), List.of(), List.of(), null));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        helper.close();
    }

    @Test
    @DisplayName("다시 열 서류 입력이 없으면 빈 값이고 커밋 후 발행을 등록하지 않는다")
    void retry_NothingToReopen_RegistersNoPublication() {
        // given
        stubRetry(Optional.empty());

        // when, then
        assertThat(service.retry(posting, submission)).isEmpty();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        then(publisher).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("다시 연 시도의 제출 버전이 확정 제출본과 다르면 빈 값이고 커밋 후 발행을 등록하지 않는다")
    void retry_SubmissionMismatch_RegistersNoPublication() {
        // given
        stubRetry(Optional.of(attempt(4, 2)));

        // when, then
        assertThat(service.retry(posting, submission)).isEmpty();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        then(publisher).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("다시 연 시도의 JD 버전이 공고의 현재 JD 버전과 다르면 빈 값이고 커밋 후 발행을 등록하지 않는다")
    void retry_JdVersionMismatch_RegistersNoPublication() {
        // given
        stubRetry(Optional.of(attempt(3, 1)));

        // when, then
        assertThat(service.retry(posting, submission)).isEmpty();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        then(publisher).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("다시 연 시도가 확정 제출본·현재 JD 버전과 같으면 커밋 후 발행을 하나 등록하고 커밋 전에는 발행하지 않는다")
    void retry_Matching_RegistersOnePublication() {
        // given
        PostingAnalysisAttempt matching = attempt(3, 2);
        stubRetry(Optional.of(matching));

        // when, then
        assertThat(service.retry(posting, submission)).contains(matching);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        then(publisher).shouldHaveNoInteractions();
        TransactionSynchronizationManager.getSynchronizations().getFirst().afterCommit();
        then(publisher).should().publish(any(), any());
    }

    private void stubRetry(Optional<PostingAnalysisAttempt> result) {
        given(attemptService.retryFailed(eq("p"), eq(1L), eq(PostingAnalysisAttempt.Stage.DOCUMENT), anyString(), any()))
                .willReturn(result);
    }

    private static PostingAnalysisAttempt attempt(int submissionVersion, int jdVersion) {
        PostingAnalysisAttempt attempt = mock(PostingAnalysisAttempt.class);
        given(attempt.getSubmissionVersion()).willReturn(submissionVersion);
        given(attempt.getJdVersion()).willReturn(jdVersion);
        return attempt;
    }
}
