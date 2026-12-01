package com.weiver.jobposting.service;

import com.weiver.company.domain.Company;
import com.weiver.company.repository.CompanyRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.dto.request.JobPostingRequestDTO;
import com.weiver.jobposting.dto.request.JobPostingUpdateDTO;
import com.weiver.jobposting.dto.response.JobPostingPageResponseDTO;
import com.weiver.jobposting.repository.EmailTemplateRepository;
import com.weiver.jobposting.repository.JobPostingRepository;
import com.weiver.jobposting.type.JobPostingStatus;
import com.weiver.notification.repository.NotificationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.domain.Sort;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JobPostingServiceTest {

    @InjectMocks
    private JobPostingService jobPostingService;

    @Mock private EmailTemplateRepository emailTemplateRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private JobPostingRepository jobPostingRepository;
    @Mock private CompanyRepository companyRepository;
    @Mock private S3Service s3Service;
    @Mock private JobPostingWriteService jobPostingWriteService;

    private static final String PUBLIC_ID = "2222";
    private static final Long JD_ID = 100L;
    private static final String NEW_BANNER_URL = "https://s3.url/email-banners/new.png";
    private static final String OLD_BANNER_URL = "https://s3.url/email-banners/old.png";

    @Test
    @DisplayName("공고 생성 성공: 임시저장이고 이미지가 없으면 S3를 호출하지 않고 임시저장으로 쓰기를 위임한다")
    void saveJobPosting_Draft_NoImage() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);

        // when
        jobPostingService.saveJobPosting(true, PUBLIC_ID, requestDTO, null);

        // then
        verify(jobPostingWriteService).createJobPosting(PUBLIC_ID, requestDTO, true, null);
        verifyNoInteractions(s3Service);
    }

    @Test
    @DisplayName("공고 생성 성공: isTemp가 null이면 임시저장이 아닌 공고로 쓰기를 위임한다")
    void saveJobPosting_NullIsTemp_NotTemporary() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);

        // when
        jobPostingService.saveJobPosting(null, PUBLIC_ID, requestDTO, null);

        // then
        verify(jobPostingWriteService).createJobPosting(PUBLIC_ID, requestDTO, false, null);
    }

    @Test
    @DisplayName("공고 생성 성공: 배너를 먼저 올린 뒤 그 URL로 쓰기를 위임하고, 성공하면 배너를 지우지 않는다")
    void saveJobPosting_WithBanner_UploadsThenWrites() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        MultipartFile banner = bannerFile();
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);

        // when
        jobPostingService.saveJobPosting(false, PUBLIC_ID, requestDTO, banner);

        // then
        InOrder inOrder = inOrder(s3Service, jobPostingWriteService);
        inOrder.verify(s3Service).publicUpload(banner, "email-banners");
        inOrder.verify(jobPostingWriteService).createJobPosting(PUBLIC_ID, requestDTO, false, NEW_BANNER_URL);
        verify(s3Service, never()).deleteFileQuietly(anyString());
    }

    @Test
    @DisplayName("공고 생성 실패: 존재하지 않는 회사면 배너를 올리지 않고 COMPANY_NOT_FOUND 예외가 발생한다")
    void saveJobPosting_CompanyNotFound_DoesNotUpload() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(false);

        // when & then
        assertThatThrownBy(() -> jobPostingService.saveJobPosting(false, PUBLIC_ID, requestDTO, bannerFile()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.COMPANY_NOT_FOUND);
        verifyNoInteractions(s3Service, jobPostingWriteService);
    }

    @Test
    @DisplayName("공고 생성 실패: DB 저장이 실패하면 방금 올린 배너를 지우고 원래 예외를 그대로 던진다")
    void saveJobPosting_WriteFails_DeletesUploadedBanner() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        MultipartFile banner = bannerFile();
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        DataIntegrityViolationException failure = new DataIntegrityViolationException("save failed");
        willThrow(failure).given(jobPostingWriteService)
                .createJobPosting(PUBLIC_ID, requestDTO, false, NEW_BANNER_URL);
        given(emailTemplateRepository.existsByEmailBannerUrl(NEW_BANNER_URL)).willReturn(false);

        // when & then
        assertThatThrownBy(() -> jobPostingService.saveJobPosting(false, PUBLIC_ID, requestDTO, banner))
                .isSameAs(failure);
        verify(s3Service).deleteFileQuietly(NEW_BANNER_URL);
    }

    @Test
    @DisplayName("공고 생성 실패: 커밋 뒤 단계(JD 분석 이벤트 발행)에서 예외가 나 DB가 배너를 참조하면 배너를 지우지 않는다")
    void saveJobPosting_FailsAfterCommit_KeepsReferencedBanner() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        MultipartFile banner = bannerFile();
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        IllegalStateException afterCommitFailure = new IllegalStateException("broker unavailable");
        willThrow(afterCommitFailure).given(jobPostingWriteService)
                .createJobPosting(PUBLIC_ID, requestDTO, false, NEW_BANNER_URL);
        given(emailTemplateRepository.existsByEmailBannerUrl(NEW_BANNER_URL)).willReturn(true);

        // when & then
        assertThatThrownBy(() -> jobPostingService.saveJobPosting(false, PUBLIC_ID, requestDTO, banner))
                .isSameAs(afterCommitFailure);
        verify(s3Service, never()).deleteFileQuietly(anyString());
    }

    @Test
    @DisplayName("공고 생성 실패: 배너 참조 여부를 확인하지 못하면 배너를 지우지 않고 원래 예외를 그대로 던진다")
    void saveJobPosting_ReferenceCheckFails_KeepsBannerAndRethrowsOriginal() {
        // given
        JobPostingRequestDTO requestDTO = mock(JobPostingRequestDTO.class);
        MultipartFile banner = bannerFile();
        given(companyRepository.existsByPublicId(PUBLIC_ID)).willReturn(true);
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        DataIntegrityViolationException failure = new DataIntegrityViolationException("commit uncertain");
        willThrow(failure).given(jobPostingWriteService)
                .createJobPosting(PUBLIC_ID, requestDTO, false, NEW_BANNER_URL);
        given(emailTemplateRepository.existsByEmailBannerUrl(NEW_BANNER_URL))
                .willThrow(new IllegalStateException("db unavailable"));

        // when & then
        assertThatThrownBy(() -> jobPostingService.saveJobPosting(false, PUBLIC_ID, requestDTO, banner))
                .isSameAs(failure);
        verify(s3Service, never()).deleteFileQuietly(anyString());
    }

    @Test
    @DisplayName("공고 수정 실패: 수정 권한이 없으면 배너를 올리지 않고 FORBIDDEN 예외가 발생한다")
    void updateJobPosting_Forbidden_DoesNotUpload() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        willThrow(new BusinessException(ErrorCode.FORBIDDEN, "공고 수정 권한이 없습니다."))
                .given(jobPostingWriteService).verifyUpdatable(JD_ID, PUBLIC_ID);

        // when & then
        assertThatThrownBy(() -> jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, bannerFile()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN);
        verifyNoInteractions(s3Service);
        verify(jobPostingWriteService, never()).updateJobPosting(any(), any(), any(), any());
    }

    @Test
    @DisplayName("공고 수정 성공: 새 배너 업로드 → DB 반영 → 교체된 기존 배너 삭제 순서로 처리한다")
    void updateJobPosting_NewBanner_DeletesReplacedBannerAfterWrite() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        MultipartFile banner = bannerFile();
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        given(jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, NEW_BANNER_URL))
                .willReturn(OLD_BANNER_URL);

        // when
        jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, banner);

        // then
        InOrder inOrder = inOrder(jobPostingWriteService, s3Service);
        inOrder.verify(jobPostingWriteService).verifyUpdatable(JD_ID, PUBLIC_ID);
        inOrder.verify(s3Service).publicUpload(banner, "email-banners");
        inOrder.verify(jobPostingWriteService).updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, NEW_BANNER_URL);
        inOrder.verify(s3Service).deleteFileQuietly(OLD_BANNER_URL);
        verify(s3Service, never()).deleteFileQuietly(NEW_BANNER_URL);
    }

    @Test
    @DisplayName("공고 수정 실패: DB 반영이 실패하면 방금 올린 배너만 지우고 원래 예외를 그대로 던진다")
    void updateJobPosting_WriteFails_DeletesOnlyNewBanner() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        MultipartFile banner = bannerFile();
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        DataIntegrityViolationException failure = new DataIntegrityViolationException("update failed");
        given(jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, NEW_BANNER_URL))
                .willThrow(failure);
        given(emailTemplateRepository.existsByEmailBannerUrl(NEW_BANNER_URL)).willReturn(false);

        // when & then
        assertThatThrownBy(() -> jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, banner))
                .isSameAs(failure);
        verify(s3Service).deleteFileQuietly(NEW_BANNER_URL);
        verify(s3Service, times(1)).deleteFileQuietly(anyString());
        verify(s3Service, never()).deleteFile(anyString());
    }

    @Test
    @DisplayName("공고 수정 실패: 커밋 뒤 단계에서 예외가 나 DB가 새 배너를 참조하면 새 배너를 지우지 않는다")
    void updateJobPosting_FailsAfterCommit_KeepsReferencedNewBanner() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        MultipartFile banner = bannerFile();
        given(s3Service.publicUpload(banner, "email-banners")).willReturn(NEW_BANNER_URL);
        IllegalStateException afterCommitFailure = new IllegalStateException("broker unavailable");
        given(jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, NEW_BANNER_URL))
                .willThrow(afterCommitFailure);
        given(emailTemplateRepository.existsByEmailBannerUrl(NEW_BANNER_URL)).willReturn(true);

        // when & then
        assertThatThrownBy(() -> jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, banner))
                .isSameAs(afterCommitFailure);
        verify(s3Service, never()).deleteFileQuietly(anyString());
    }

    @Test
    @DisplayName("공고 수정 성공: 배너 삭제 플래그가 있으면 새 배너를 올리지 않고, DB 반영 뒤 기존 배너를 지운다")
    void updateJobPosting_DeleteFlag_SkipsUploadAndDeletesOldBanner() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        given(updateDTO.isEmailBannerDeleted()).willReturn(true);
        given(jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null)).willReturn(OLD_BANNER_URL);

        // when
        jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, bannerFile());

        // then
        verify(s3Service, never()).publicUpload(any(), anyString());
        InOrder inOrder = inOrder(jobPostingWriteService, s3Service);
        inOrder.verify(jobPostingWriteService).updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);
        inOrder.verify(s3Service).deleteFileQuietly(OLD_BANNER_URL);
    }

    @Test
    @DisplayName("공고 수정 성공: 배너 변경이 없으면 S3를 호출하지 않는다")
    void updateJobPosting_NoBannerChange_NoS3() {
        // given
        JobPostingUpdateDTO updateDTO = mock(JobPostingUpdateDTO.class);
        given(jobPostingWriteService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null)).willReturn(null);

        // when
        jobPostingService.updateJobPosting(JD_ID, PUBLIC_ID, updateDTO, null);

        // then
        verifyNoInteractions(s3Service);
    }

    @Test
    @DisplayName("공고 목록 조회 성공: 생성 시각과 ID 내림차순으로 정렬하고 Slice 정보를 반환한다")
    void searchJobPostingsList_ReturnsStableSlice() {
        // given
        String publicId = "2222";
        int page = 0;
        int size = 10;

        JobPosting jobPosting = mock(JobPosting.class);
        given(jobPosting.getJdId()).willReturn(1L);
        given(jobPosting.getStatus()).willReturn(JobPostingStatus.ACTIVE);

        Slice<JobPosting> jobPostingSlice = new SliceImpl<>(List.of(jobPosting), PageRequest.of(page, size), true);
        given(jobPostingRepository.findByCompany_PublicId(eq(publicId), any(Pageable.class)))
                .willReturn(jobPostingSlice);
        given(notificationRepository.countNewApplicantsByJdIds(anyList())).willReturn(List.of());

        // when
        JobPostingPageResponseDTO result = jobPostingService.searchJobPostingsList(publicId, null, page, size);

        // then
        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(jobPostingRepository).findByCompany_PublicId(eq(publicId), pageableCaptor.capture());

        Sort.Order order = pageableCaptor.getValue().getSort().getOrderFor("createTime");
        assertThat(order).isNotNull();
        assertThat(order.getDirection()).isEqualTo(Sort.Direction.DESC);
        assertThat(pageableCaptor.getValue().getSort()).containsExactly(
                Sort.Order.desc("createTime"), Sort.Order.desc("jdId"));
        assertThat(result.content()).hasSize(1);
        assertThat(result.content().getFirst().newApplicantCount()).isZero();
        assertThat(result.pageable().hasNext()).isTrue();
        assertThat(result.pageable().isLast()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"-1,3", "0,0", "0,-1", "0,101"})
    void searchJobPostingsList_RejectsInvalidPageRequest(int page, int size) {
        assertThatThrownBy(() -> jobPostingService.searchJobPostingsList("company", null, page, size))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verifyNoInteractions(jobPostingRepository, notificationRepository);
    }

    @Test
    void searchJobPostingsList_EmptySliceSkipsAggregation() {
        given(jobPostingRepository.findByCompany_PublicId(eq("company"), any(Pageable.class)))
                .willReturn(new SliceImpl<>(List.of(), PageRequest.of(0, 100), false));
        JobPostingPageResponseDTO result = jobPostingService.searchJobPostingsList("company", null, 0, 100);
        assertThat(result.content()).isEmpty();
        assertThat(result.pageable().pageSize()).isEqualTo(100);
        assertThat(result.pageable().hasNext()).isFalse();
        assertThat(result.pageable().isLast()).isTrue();
        verifyNoInteractions(notificationRepository);
    }

    @Test
    void searchJobPostingsList_FiltersStatusAndMapsGroupedCounts() {
        JobPosting first = JobPosting.builder().jdId(10L).status(JobPostingStatus.ACTIVE).build();
        JobPosting second = JobPosting.builder().jdId(9L).status(JobPostingStatus.ACTIVE).build();
        given(jobPostingRepository.findByCompany_PublicIdAndStatus(eq("company"), eq(JobPostingStatus.ACTIVE), any(Pageable.class)))
                .willReturn(new SliceImpl<>(List.of(first, second), PageRequest.of(1, 3), false));
        given(notificationRepository.countNewApplicantsByJdIds(List.of(10L, 9L)))
                .willReturn(Collections.singletonList(new Object[]{10L, 2L}));
        JobPostingPageResponseDTO result = jobPostingService.searchJobPostingsList("company", JobPostingStatus.ACTIVE, 1, 3);
        assertThat(result.content()).extracting(d -> d.newApplicantCount()).containsExactly(2L, 0L);
        assertThat(result.pageable().pageNumber()).isEqualTo(1);
        assertThat(result.pageable().isLast()).isTrue();
        verify(notificationRepository).countNewApplicantsByJdIds(List.of(10L, 9L));
        verify(jobPostingRepository, never()).findByCompany_PublicId(any(), any());
    }

    private static MultipartFile bannerFile() {
        return new MockMultipartFile("bannerImage", "banner.png", "image/png", new byte[]{1, 2, 3});
    }
}
