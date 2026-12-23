package com.weiver.jobposting.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.interview.repository.InterviewSessionRepository;
import com.weiver.interview.type.InterviewSessionStatus;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.dto.request.ApplicantJobPostingNoteRequestDTO;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class ApplicantJobPostingServiceTest {

    private static final String APPLICANT_PUBLIC_ID = "applicant-public-id";
    private static final String POSTING_PUBLIC_ID = "0f8fad5b-d9cb-469f-a165-70867728950e";

    @Mock private ApplicantJobPostingRepository repository;
    @Mock private ApplicantProvider applicantProvider;
    @Mock private PostingEditLockService editLock;
    @Mock private InterviewSessionRepository interviewSessions;

    @InjectMocks private ApplicantJobPostingService service;

    @Test
    @DisplayName("노트 조회: 저장한 노트가 없으면 note는 null이다")
    void getNote_ReturnsNullWhenEmpty() {
        // given
        givenOwnedPosting(posting(null));

        // when & then
        assertThat(service.getNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID).note()).isNull();
    }

    @Test
    @DisplayName("노트 저장: 본인 공고의 노트를 통째로 바꾸고 바뀐 값을 돌려준다")
    void updateNote_ReplacesNote() {
        // given
        ApplicantJobPosting posting = posting("이전 노트");
        givenLockedPosting(posting);

        // when
        String saved = service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID,
                new ApplicantJobPostingNoteRequestDTO("새 노트")).note();

        // then
        assertThat(saved).isEqualTo("새 노트");
        assertThat(posting.getNote()).isEqualTo("새 노트");
    }

    @Test
    @DisplayName("노트 저장: 공백뿐이면 노트를 비운다")
    void updateNote_ClearsWhenBlank() {
        // given
        ApplicantJobPosting posting = posting("이전 노트");
        givenLockedPosting(posting);

        // when
        service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID, new ApplicantJobPostingNoteRequestDTO("   "));

        // then
        assertThat(posting.getNote()).isNull();
    }

    @Test
    @DisplayName("노트 저장: null이면 노트를 비운다")
    void updateNote_ClearsWhenNull() {
        // given
        ApplicantJobPosting posting = posting("이전 노트");
        givenLockedPosting(posting);

        // when
        service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID, new ApplicantJobPostingNoteRequestDTO(null));

        // then
        assertThat(posting.getNote()).isNull();
    }

    @Test
    @DisplayName("노트 조회·저장: 타인·미존재 공고면 JOB_POSTING_NOT_FOUND다")
    void note_RejectsNotOwnedPosting() {
        // given
        given(repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(POSTING_PUBLIC_ID, APPLICANT_PUBLIC_ID))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> service.getNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
        assertThatThrownBy(() -> service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID,
                new ApplicantJobPostingNoteRequestDTO("노트")))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
    }

    @Test
    @DisplayName("삭제: 진행 중인 분석·면접이 없으면 삭제 시각을 채우고 행은 지우지 않는다")
    void delete_HidesPosting() {
        // given
        ApplicantJobPosting posting = posting("노트");
        givenLockedPosting(posting);
        given(editLock.stateOf(posting)).willReturn(new PostingEditLockService.LockState(true, true, false));
        given(interviewSessions.existsByJobPostingAndSessionStatusIn(posting, InterviewSessionStatus.AWAITING_AI))
                .willReturn(false);

        // when
        service.delete(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID);

        // then
        assertThat(posting.isDeleted()).isTrue();
        then(repository).should(never()).delete(any());
    }

    @Test
    @DisplayName("삭제: JD·서류 분석이 진행 중이면 POSTING_ANALYSIS_IN_PROGRESS로 거부한다")
    void delete_RejectsWhileAnalyzing() {
        // given
        ApplicantJobPosting posting = posting(null);
        givenLockedPosting(posting);
        given(editLock.stateOf(posting)).willReturn(new PostingEditLockService.LockState(true, false, true));

        // when & then
        assertThatThrownBy(() -> service.delete(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.POSTING_ANALYSIS_IN_PROGRESS);
        assertThat(posting.isDeleted()).isFalse();
    }

    @Test
    @DisplayName("삭제한 공고: 조회·쓰기·재삭제는 JOB_POSTING_NOT_FOUND이고, 리포트 화면용 조회와 노트는 된다")
    void deletedPosting_OnlyReportAccess() {
        // given
        ApplicantJobPosting posting = posting("노트");
        posting.delete(LocalDateTime.now());
        givenOwnedPosting(posting);
        givenLockedPosting(posting);

        // when & then
        List<ThrowingCallable> blocked = List.of(
                () -> service.requireOwnedPosting(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID),
                () -> service.requireOwnedPostingForUpdate(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID),
                () -> service.requireOwnedPostingForDocumentEdit(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID),
                () -> service.delete(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID));
        for (ThrowingCallable call : blocked) {
            assertThatThrownBy(call)
                    .isInstanceOf(BusinessException.class)
                    .extracting("code")
                    .isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
        }
        assertThat(service.requireOwnedPostingIncludingDeleted(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID)).isSameAs(posting);
        assertThat(service.getNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID).note()).isEqualTo("노트");
        assertThat(service.updateNote(APPLICANT_PUBLIC_ID, POSTING_PUBLIC_ID,
                new ApplicantJobPostingNoteRequestDTO("새 노트")).note()).isEqualTo("새 노트");
    }

    private void givenLockedPosting(ApplicantJobPosting posting) {
        given(repository.findOwnedForUpdate(POSTING_PUBLIC_ID, APPLICANT_PUBLIC_ID)).willReturn(Optional.of(posting));
    }

    private void givenOwnedPosting(ApplicantJobPosting posting) {
        given(repository.findByPublicIdAndApplicant_PublicIdAndApplicant_DeletedFalse(POSTING_PUBLIC_ID, APPLICANT_PUBLIC_ID))
                .willReturn(Optional.of(posting));
    }

    private ApplicantJobPosting posting(String note) {
        return ApplicantJobPosting.builder()
                .jobPostingId(10L)
                .publicId(POSTING_PUBLIC_ID)
                .applicant(Applicant.builder().applicantId(1L).publicId(APPLICANT_PUBLIC_ID).build())
                .companyName("회사 A")
                .positionName("백엔드")
                .description("공고 내용")
                .note(note)
                .build();
    }
}
