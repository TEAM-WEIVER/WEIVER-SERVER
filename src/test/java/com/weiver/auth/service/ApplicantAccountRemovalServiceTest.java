package com.weiver.auth.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantWithdrawalDataService;
import com.weiver.applicant.type.ApplicantStatus;
import com.weiver.auth.domain.ApplicantKakaoAccount;
import com.weiver.auth.repository.ApplicantKakaoAccountRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApplicantAccountRemovalServiceTest {

    private static final String PUBLIC_ID = "applicant-id";
    private static final long APPLICANT_ID = 1L;
    private static final long KAKAO_ID = 7L;
    private static final LocalDateTime RECEIVED_AT = LocalDateTime.of(2026, 11, 30, 12, 0);

    @Mock private ApplicantRepository applicants;
    @Mock private ApplicantKakaoAccountRepository links;
    @Mock private KakaoOAuthClient kakao;
    @Mock private ApplicantAuthService auth;
    @Mock private ApplicantWithdrawalDataService withdrawalData;
    @InjectMocks private ApplicantAccountRemovalService service;

    @Test
    void directUnlinkRetainsPasswordAccountAndRevokesSessions() {
        Applicant applicant = applicant("password-hash");
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCurrentLink(applicant, link);

        assertThat(service.unlinkKakao(PUBLIC_ID)).isTrue();

        var order = inOrder(kakao, links, auth);
        order.verify(kakao).unlink(KAKAO_ID);
        order.verify(links).delete(link);
        order.verify(links).flush();
        order.verify(auth).invalidateSessions(applicant);
        verifyNoInteractions(withdrawalData);
    }

    @Test
    void directUnlinkRejectsKakaoOnlyAccount() {
        Applicant applicant = applicant(null);
        stubCurrentLink(applicant, link(applicant, 1L));

        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> service.unlinkKakao(PUBLIC_ID))
                .withMessage(ErrorCode.KAKAO_PASSWORD_REQUIRED.defaultMessage);

        verifyNoInteractions(kakao, auth, withdrawalData);
    }

    @Test
    void directUnlinkIsSafeToRepeatAfterMappingIsRemoved() {
        Applicant applicant = applicant("password-hash");
        when(applicants.findByPublicIdAndDeletedFalseForUpdate(PUBLIC_ID)).thenReturn(Optional.of(applicant));

        assertThat(service.unlinkKakao(PUBLIC_ID)).isFalse();

        verifyNoInteractions(kakao, auth, withdrawalData);
    }

    @Test
    void withdrawUnlinksAndPurgesKakaoAccount() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCurrentLink(applicant, link);

        service.withdraw(PUBLIC_ID);

        var order = inOrder(kakao, links, withdrawalData, auth);
        order.verify(kakao).unlink(KAKAO_ID);
        order.verify(links).delete(link);
        order.verify(withdrawalData).purge(applicant);
        order.verify(auth).invalidateSessions(applicant);
    }

    @Test
    void withdrawPurgesPasswordOnlyAccount() {
        Applicant applicant = applicant("password-hash");
        when(applicants.findByPublicIdAndDeletedFalseForUpdate(PUBLIC_ID)).thenReturn(Optional.of(applicant));

        service.withdraw(PUBLIC_ID);

        verify(withdrawalData).purge(applicant);
        verify(auth).invalidateSessions(applicant);
        verifyNoInteractions(kakao);
    }

    @Test
    void withdrawRejectsMissingApplicant() {
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> service.withdraw(PUBLIC_ID))
                .withMessage(ErrorCode.APPLICANT_NOT_FOUND.defaultMessage);

        verifyNoInteractions(links, kakao, auth, withdrawalData);
    }

    @Test
    void withdrawNeverPurgesWhenKakaoUnlinkFails() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCurrentLink(applicant, link);
        doThrow(new BusinessException(ErrorCode.KAKAO_PROVIDER_ERROR)).when(kakao).unlink(KAKAO_ID);

        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> service.withdraw(PUBLIC_ID))
                .withMessage(ErrorCode.KAKAO_PROVIDER_ERROR.defaultMessage);

        verify(links).findByApplicant_ApplicantId(APPLICANT_ID);
        verifyNoMoreInteractions(links);
        verifyNoInteractions(withdrawalData, auth);
    }

    @Test
    void localPurgeFailureDoesNotRevokeTheSessionNeededToRetry() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCurrentLink(applicant, link);
        doThrow(new IllegalStateException("purge failed")).when(withdrawalData).purge(applicant);

        assertThatThrownBy(() -> service.withdraw(PUBLIC_ID)).isInstanceOf(IllegalStateException.class);

        verify(kakao).unlink(KAKAO_ID);
        verifyNoInteractions(auth);
    }

    @Test
    void externalUnlinkOfKakaoOnlyAccountPurgesAndRevokesSessions() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCallbackLink(applicant, link, link);

        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        var order = inOrder(links, applicants, kakao);
        order.verify(links).lockKakaoUser(KAKAO_ID);
        order.verify(applicants).findByIdAndDeletedFalseForUpdate(APPLICANT_ID);
        order.verify(kakao).isConnected(KAKAO_ID);
        order.verify(links).delete(link);
        verify(withdrawalData).purge(applicant);
        verify(auth).invalidateSessions(applicant);
    }

    @Test
    void externalUnlinkOfPasswordAccountRemovesMappingAndRevokesSessions() {
        Applicant applicant = applicant("password-hash");
        ApplicantKakaoAccount link = link(applicant, 1L);
        stubCallbackLink(applicant, link, link);

        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        verify(links).delete(link);
        verify(auth).invalidateSessions(applicant);
        verifyNoInteractions(withdrawalData);
    }

    @Test
    void duplicateExternalUnlinkWithNoLinkHasNoSideEffects() {
        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        verifyNoInteractions(applicants, kakao, withdrawalData, auth);
    }

    @Test
    void lateExternalUnlinkAfterReconnectionLeavesCurrentAccountIntact() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount newLink = link(applicant, 2L);
        stubCallbackLink(applicant, newLink, newLink);
        when(kakao.isConnected(KAKAO_ID)).thenReturn(true);

        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        verifyNoInteractions(withdrawalData, auth);
        verify(links).lockKakaoUser(KAKAO_ID);
        verify(links).findByKakaoUserId(KAKAO_ID);
        verify(links).findByApplicant_ApplicantId(APPLICANT_ID);
        verifyNoMoreInteractions(links);
    }

    @Test
    void replayDoesNotRemoveALinkCreatedAfterTheOriginalReceipt() {
        Applicant applicant = applicant(null);
        ApplicantKakaoAccount newLink = link(applicant, 2L);
        ReflectionTestUtils.setField(newLink, "createTime", RECEIVED_AT.plusSeconds(1));
        stubCallbackLink(applicant, newLink, newLink);

        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        verifyNoInteractions(kakao, withdrawalData, auth);
        verify(links).lockKakaoUser(KAKAO_ID);
        verify(links).findByKakaoUserId(KAKAO_ID);
        verify(links).findByApplicant_ApplicantId(APPLICANT_ID);
        verifyNoMoreInteractions(links);
    }

    @Test
    void externalUnlinkIgnoresMappingReplacedWhileWaitingForLock() {
        Applicant applicant = applicant(null);
        stubCallbackLink(applicant, link(applicant, 1L), link(applicant, 2L));

        service.handleKakaoUnlink(KAKAO_ID, RECEIVED_AT);

        verifyNoInteractions(kakao, withdrawalData, auth);
    }

    private void stubCallbackLink(Applicant applicant, ApplicantKakaoAccount initial, ApplicantKakaoAccount current) {
        when(links.findByKakaoUserId(KAKAO_ID)).thenReturn(Optional.of(initial));
        when(applicants.findByIdAndDeletedFalseForUpdate(APPLICANT_ID)).thenReturn(Optional.of(applicant));
        when(links.findByApplicant_ApplicantId(APPLICANT_ID)).thenReturn(Optional.of(current));
    }

    private void stubCurrentLink(Applicant applicant, ApplicantKakaoAccount link) {
        when(applicants.findByPublicIdAndDeletedFalseForUpdate(PUBLIC_ID)).thenReturn(Optional.of(applicant));
        when(links.findByApplicant_ApplicantId(APPLICANT_ID)).thenReturn(Optional.of(link));
    }

    private Applicant applicant(String password) {
        Applicant applicant = Applicant.builder().publicId(PUBLIC_ID).email("applicant@example.com")
                .password(password).status(ApplicantStatus.ACTIVE).build();
        ReflectionTestUtils.setField(applicant, "applicantId", APPLICANT_ID);
        return applicant;
    }

    private ApplicantKakaoAccount link(Applicant applicant, Long id) {
        ApplicantKakaoAccount link = ApplicantKakaoAccount.builder().applicant(applicant).kakaoUserId(KAKAO_ID).build();
        ReflectionTestUtils.setField(link, "id", id);
        ReflectionTestUtils.setField(link, "createTime", RECEIVED_AT.minusSeconds(1));
        return link;
    }
}
