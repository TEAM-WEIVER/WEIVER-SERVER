package com.weiver.domain.auth.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAgreement;
import com.weiver.applicant.repository.ApplicantAgreementRepository;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.type.ApplicantStatus;
import com.weiver.auth.domain.ApplicantKakaoAccount;
import com.weiver.auth.dto.KakaoProfile;
import com.weiver.auth.dto.request.ApplicantAgreementRequestDTO;
import com.weiver.auth.dto.request.ApplicantEmailSendRequestDTO;
import com.weiver.auth.dto.request.ApplicantEmailVerifyRequestDTO;
import com.weiver.auth.dto.request.ApplicantLoginRequestDTO;
import com.weiver.auth.dto.request.ApplicantPasswordChangeRequestDTO;
import com.weiver.auth.dto.request.ApplicantPasswordSetupRequestDTO;
import com.weiver.auth.dto.request.ApplicantPasswordUpdateRequestDTO;
import com.weiver.auth.dto.request.ApplicantPasswordVerifyRequestDTO;
import com.weiver.auth.dto.request.ApplicantSignupCompleteRequestDTO;
import com.weiver.auth.dto.request.ApplicantSignupInitRequestDTO;
import com.weiver.auth.dto.response.ApplicantEmailVerifyResponseDTO;
import com.weiver.auth.dto.response.ApplicantPasswordVerifyResponseDTO;
import com.weiver.auth.dto.response.ApplicantSignupInitResponseDTO;
import com.weiver.auth.repository.ApplicantEmailSendLimitRepository;
import com.weiver.auth.repository.ApplicantEmailVerificationRepository;
import com.weiver.auth.repository.ApplicantKakaoAccountRepository;
import com.weiver.auth.repository.ApplicantPasswordReauthTokenRepository;
import com.weiver.auth.repository.ApplicantSignupTokenRepository;
import com.weiver.auth.repository.LoginAttemptRepository;
import com.weiver.auth.service.ApplicantAuthService;
import com.weiver.auth.service.ApplicantVerificationCodeGenerator;
import com.weiver.auth.service.dto.ApplicantLoginResult;
import com.weiver.auth.service.EmailVerificationService;
import com.weiver.auth.service.KakaoApplicantAccountService;
import com.weiver.applicant.service.ApplicantProvider;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.jwt.repository.RefreshTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ApplicantAuthServiceTest {

    @InjectMocks
    private ApplicantAuthService applicantAuthService;

    @Mock private ApplicantRepository applicantRepository;
    @Mock private ApplicantAgreementRepository applicantAgreementRepository;
    @Mock private ApplicantEmailVerificationRepository emailVerificationRepository;
    @Mock private ApplicantKakaoAccountRepository applicantKakaoAccountRepository;
    @Mock private ApplicantSignupTokenRepository signupTokenRepository;
    @Mock private ApplicantPasswordReauthTokenRepository passwordReauthTokenRepository;
    @Mock private ApplicantVerificationCodeGenerator codeGenerator;
    @Mock private EmailVerificationService emailVerificationService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtTokenProvider jwtTokenProvider;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private TokenVersionRepository tokenVersionRepository;
    @Mock private ApplicantProvider applicantProvider;
    @Mock private ApplicantEmailSendLimitRepository emailSendLimitRepository;
    @Mock private LoginAttemptRepository loginAttemptRepository;

    @BeforeEach
    void enableTestEmailBypass() {
        // @Value 프로퍼티는 Mockito가 주입하지 않으므로, 테스트 도메인 우회 검증을 위해 플래그를 활성화한다.
        ReflectionTestUtils.setField(applicantAuthService, "testEmailBypassEnabled", true);
    }

    @Test
    @DisplayName("이메일 인증번호 전송 성공 시 시도 카운터는 유지한 채 코드 저장 + 메일 발송")
    public void sendEmailCode_success() {
        // given
        String email = "user@test.com";
        String code = "123456";
        ApplicantEmailSendRequestDTO request = new ApplicantEmailSendRequestDTO(email);

        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(codeGenerator.generateCode()).thenReturn(code);

        // when
        applicantAuthService.sendEmailCode(request);

        // then
        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository).saveCode(eq(email), eq(code), any(Duration.class));
        verify(emailVerificationService).sendVerificationCode(email, code);
        verify(emailVerificationRepository, never()).deleteCode(anyString());
    }

    @Test
    @DisplayName("ACTIVE 상태의 동일 이메일이면 EMAIL_ALREADY_EXISTS 예외 발생")
    public void sendEmailCode_emailAlreadyExists() {
        // given
        String email = "exists@test.com";
        ApplicantEmailSendRequestDTO request = new ApplicantEmailSendRequestDTO(email);

        Applicant active = activeApplicant(email);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(active));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.sendEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_ALREADY_EXISTS.defaultMessage);

        verify(codeGenerator, never()).generateCode();
        verify(emailVerificationRepository, never()).saveCode(anyString(), anyString(), any(Duration.class));
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
    }

    @Test
    @DisplayName("PENDING 상태의 동일 이메일이면 인증번호 전송을 허용한다.")
    public void sendEmailCode_allowsPending() {
        // given
        String email = "pending@test.com";
        String code = "123456";
        ApplicantEmailSendRequestDTO request = new ApplicantEmailSendRequestDTO(email);

        Applicant pending = pendingApplicant(email);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(pending));
        when(codeGenerator.generateCode()).thenReturn(code);

        // when
        applicantAuthService.sendEmailCode(request);

        // then
        verify(emailVerificationRepository).saveCode(eq(email), eq(code), any(Duration.class));
        verify(emailVerificationService).sendVerificationCode(email, code);
    }

    @Test
    @DisplayName("테스트 도메인 이메일이면 인증번호 생성/저장/메일 발송 없이 성공한다.")
    public void sendEmailCode_testBypassEmailSkipsEmailSend() {
        // given
        String email = "qa@weiver.test";
        ApplicantEmailSendRequestDTO request = new ApplicantEmailSendRequestDTO(email);

        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());

        // when
        applicantAuthService.sendEmailCode(request);

        // then
        verify(emailVerificationRepository).deleteCode(email);
        verify(emailVerificationRepository).deleteAttemptCount(email);
        verify(codeGenerator, never()).generateCode();
        verify(emailVerificationRepository, never()).saveCode(anyString(), anyString(), any(Duration.class));
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
    }

    @Test
    @DisplayName("메일 발송 실패 시 저장한 코드를 삭제하고 EMAIL_SEND_FAILED 예외 발생")
    public void sendEmailCode_mailSendFails() {
        // given
        String email = "user@test.com";
        String code = "123456";
        ApplicantEmailSendRequestDTO request = new ApplicantEmailSendRequestDTO(email);

        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(codeGenerator.generateCode()).thenReturn(code);
        doThrow(new RuntimeException("smtp down")).when(emailVerificationService).sendVerificationCode(anyString(), anyString());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.sendEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_SEND_FAILED.defaultMessage);

        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository).saveCode(eq(email), eq(code), any(Duration.class));
        verify(emailVerificationRepository).deleteCode(email);
    }

    @Test
    @DisplayName("이메일 인증번호 검증 성공 시 코드/카운터를 정리하고 verificationToken을 발급한다.")
    public void verifyEmailCode_success() {
        // given
        String email = "user@test.com";
        String code = "123456";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, code);

        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.of(code));
        when(emailVerificationRepository.incrementAttemptCount(eq(email), any(Duration.class))).thenReturn(1L);

        // when
        ApplicantEmailVerifyResponseDTO response = applicantAuthService.verifyEmailCode(request);

        // then
        assertThat(response.verificationToken()).isNotBlank();
        verify(emailVerificationRepository).findCodeByEmail(email);
        verify(emailVerificationRepository).incrementAttemptCount(eq(email), any(Duration.class));
        verify(emailVerificationRepository).saveVerifiedToken(eq(response.verificationToken()), eq(email), any(Duration.class));
        verify(emailVerificationRepository).deleteCode(email);
        verify(emailVerificationRepository).deleteAttemptCount(email);
    }

    @Test
    @DisplayName("테스트 도메인 이메일은 고정 인증번호로 verificationToken을 발급한다.")
    public void verifyEmailCode_testBypassEmailSuccess() {
        // given
        String email = "qa@weiver.test";
        String code = "000000";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, code);

        // when
        ApplicantEmailVerifyResponseDTO response = applicantAuthService.verifyEmailCode(request);

        // then
        assertThat(response.verificationToken()).isNotBlank();
        verify(emailVerificationRepository).deleteCode(email);
        verify(emailVerificationRepository).deleteAttemptCount(email);
        verify(emailVerificationRepository).saveVerifiedToken(eq(response.verificationToken()), eq(email), any(Duration.class));
        verify(emailVerificationRepository, never()).findCodeByEmail(anyString());
        verify(emailVerificationRepository, never()).incrementAttemptCount(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("테스트 도메인 이메일도 고정 인증번호가 틀리면 INVALID_VERIFICATION_CODE 예외")
    public void verifyEmailCode_testBypassEmailInvalidCode() {
        // given
        String email = "qa@weiver.test";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, "111111");

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_VERIFICATION_CODE.defaultMessage);

        verify(emailVerificationRepository, never()).findCodeByEmail(anyString());
        verify(emailVerificationRepository, never()).incrementAttemptCount(anyString(), any(Duration.class));
        verify(emailVerificationRepository, never()).saveVerifiedToken(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("저장된 코드가 없으면 VERIFICATION_CODE_EXPIRED 예외 (카운터 증가 없음)")
    public void verifyEmailCode_expired() {
        // given
        String email = "user@test.com";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, "123456");

        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.VERIFICATION_CODE_EXPIRED.defaultMessage);

        verify(emailVerificationRepository, never()).incrementAttemptCount(anyString(), any(Duration.class));
        verify(emailVerificationRepository, never()).saveVerifiedToken(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("코드 불일치 시 INVALID_VERIFICATION_CODE 예외 (코드/카운터는 살아있음)")
    public void verifyEmailCode_invalidCode() {
        // given
        String email = "user@test.com";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, "111111");

        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.of("999999"));
        when(emailVerificationRepository.incrementAttemptCount(eq(email), any(Duration.class))).thenReturn(2L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_VERIFICATION_CODE.defaultMessage);

        verify(emailVerificationRepository).findCodeByEmail(email);
        verify(emailVerificationRepository).incrementAttemptCount(eq(email), any(Duration.class));
        verify(emailVerificationRepository, never()).deleteCode(anyString());
        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository, never()).saveVerifiedToken(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("시도 횟수 한도 초과 시 코드만 소각하고 카운터는 남긴 채 TOO_MANY_VERIFICATION_ATTEMPTS 예외")
    public void verifyEmailCode_tooManyAttempts() {
        // given
        String email = "user@test.com";
        ApplicantEmailVerifyRequestDTO request = new ApplicantEmailVerifyRequestDTO(email, "111111");

        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.of("999999"));
        // 최대 5회 -> 6번째 시도부터 차단
        when(emailVerificationRepository.incrementAttemptCount(eq(email), any(Duration.class))).thenReturn(6L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.TOO_MANY_VERIFICATION_ATTEMPTS.defaultMessage);

        verify(emailVerificationRepository).deleteCode(email);
        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository, never()).saveVerifiedToken(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 성공 시 PENDING 회원을 저장하고 signupToken을 발급한다.")
    public void initSignup_success() {
        // given
        String email = "new@test.com";
        String password = "Pass1234!";
        String verificationToken = "verification-token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                email, password, password, verificationToken
        );

        when(emailVerificationRepository.findAndDeleteVerifiedToken(verificationToken))
                .thenReturn(Optional.of(email));
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(passwordEncoder.encode(password)).thenReturn("encoded");

        String expectedPublicId = "test-public-id";
        Applicant saved = Applicant.builder()
                .email(email)
                .password("encoded")
                .role(UserRole.APPLICANT)
                .publicId(expectedPublicId)
                .build();
        ReflectionTestUtils.setField(saved, "applicantId", 1L);
        when(applicantRepository.save(any(Applicant.class))).thenReturn(saved);

        // when
        ApplicantSignupInitResponseDTO response = applicantAuthService.initSignup(request);

        // then
        assertThat(response.signupToken()).isNotBlank();
        verify(emailVerificationRepository).findAndDeleteVerifiedToken(verificationToken);
        verify(applicantRepository).save(any(Applicant.class));
        verify(applicantRepository).flush();
        verify(signupTokenRepository).save(eq(response.signupToken()), eq(expectedPublicId), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 재시도: 기존 PENDING 회원이 있으면 비밀번호를 갱신하고 새 signupToken을 발급한다.")
    public void initSignup_overwritesPending() {
        // given
        String email = "pending@test.com";
        String password = "NewPass1234!";
        String verificationToken = "verification-token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                email, password, password, verificationToken
        );

        Applicant existingPending = pendingApplicant(email);
        when(emailVerificationRepository.findAndDeleteVerifiedToken(verificationToken))
                .thenReturn(Optional.of(email));
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(existingPending));
        when(passwordEncoder.encode(password)).thenReturn("encoded-new");

        // when
        ApplicantSignupInitResponseDTO response = applicantAuthService.initSignup(request);

        // then
        assertThat(response.signupToken()).isNotBlank();
        assertThat(existingPending.getPassword()).isEqualTo("encoded-new");
        verify(applicantRepository, never()).save(any(Applicant.class));
        verify(applicantRepository, never()).flush();
        verify(signupTokenRepository).save(eq(response.signupToken()), eq(existingPending.getPublicId()), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 - ACTIVE 상태 회원이 있으면 EMAIL_ALREADY_EXISTS 예외")
    public void initSignup_activeAlreadyExists() {
        // given
        String email = "active@test.com";
        String password = "Pass1234!";
        String verificationToken = "verification-token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                email, password, password, verificationToken
        );

        when(emailVerificationRepository.findAndDeleteVerifiedToken(verificationToken))
                .thenReturn(Optional.of(email));
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(activeApplicant(email)));
        when(passwordEncoder.encode(password)).thenReturn("encoded");

        // when & then
        assertThatThrownBy(() -> applicantAuthService.initSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_ALREADY_EXISTS.defaultMessage);

        verify(signupTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 - 비밀번호와 비밀번호 확인이 다르면 PASSWORD_CONFIRM_NOT_MATCH 예외 (토큰 소비 안 함)")
    public void initSignup_passwordConfirmMismatch() {
        // given
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                "user@test.com", "Pass1234!", "Different1!", "token"
        );

        // when & then
        assertThatThrownBy(() -> applicantAuthService.initSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.PASSWORD_CONFIRM_NOT_MATCH.defaultMessage);

        verify(emailVerificationRepository, never()).findAndDeleteVerifiedToken(anyString());
        verify(applicantRepository, never()).save(any(Applicant.class));
        verify(signupTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 - verification 토큰이 Redis에 없으면 EMAIL_NOT_VERIFIED 예외")
    public void initSignup_verificationTokenNotFound() {
        // given
        String token = "missing-token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                "user@test.com", "Pass1234!", "Pass1234!", token
        );

        when(emailVerificationRepository.findAndDeleteVerifiedToken(token))
                .thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.initSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_NOT_VERIFIED.defaultMessage);

        verify(applicantRepository, never()).save(any(Applicant.class));
        verify(signupTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 - verification 토큰의 이메일과 요청 이메일이 다르면 EMAIL_NOT_VERIFIED 예외")
    public void initSignup_emailMismatch() {
        // given
        String token = "token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                "request@test.com", "Pass1234!", "Pass1234!", token
        );

        when(emailVerificationRepository.findAndDeleteVerifiedToken(token))
                .thenReturn(Optional.of("other@test.com"));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.initSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_NOT_VERIFIED.defaultMessage);

        verify(applicantRepository, never()).save(any(Applicant.class));
        verify(signupTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 1단계 - DB unique 제약 위반(race condition) 시 EMAIL_ALREADY_EXISTS 예외")
    public void initSignup_uniqueViolationOnRace() {
        // given
        String email = "race@test.com";
        String token = "token";
        ApplicantSignupInitRequestDTO request = new ApplicantSignupInitRequestDTO(
                email, "Pass1234!", "Pass1234!", token
        );

        when(emailVerificationRepository.findAndDeleteVerifiedToken(token))
                .thenReturn(Optional.of(email));
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(passwordEncoder.encode(anyString())).thenReturn("encoded");
        when(applicantRepository.save(any(Applicant.class)))
                .thenThrow(new DataIntegrityViolationException("unique violation"));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.initSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_ALREADY_EXISTS.defaultMessage);

        verify(signupTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("회원가입 2단계 성공 시 signupToken 소비 -> Agreement 저장 -> Applicant ACTIVE 전환 + 토큰 발급")
    public void completeSignup_success() {
        // given
        String signupToken = "signup-token";
        String publicId = "applicant-public-id";
        long tokenVersion = 0L;
        long ttlMillis = 1000L * 60 * 60 * 24 * 14;
        ApplicantSignupCompleteRequestDTO request = new ApplicantSignupCompleteRequestDTO(
                signupToken, allTrueAgreements()
        );

        Applicant pending = pendingApplicant("new@test.com");
        ReflectionTestUtils.setField(pending, "publicId", publicId);

        when(signupTokenRepository.findAndDelete(signupToken)).thenReturn(Optional.of(publicId));
        when(applicantRepository.findByPublicIdAndDeletedFalse(publicId)).thenReturn(Optional.of(pending));
        when(tokenVersionRepository.getCurrentVersion(publicId, UserRole.APPLICANT)).thenReturn(tokenVersion);
        when(jwtTokenProvider.createAccessToken(publicId, UserRole.APPLICANT, tokenVersion)).thenReturn("access");
        when(jwtTokenProvider.createRefreshToken(publicId, UserRole.APPLICANT, tokenVersion)).thenReturn("refresh");
        when(jwtTokenProvider.getRefreshTokenExpirationMillis()).thenReturn(ttlMillis);

        // when
        ApplicantLoginResult result = applicantAuthService.completeSignup(request);

        // then
        assertThat(result.accessToken()).isEqualTo("access");
        assertThat(result.refreshToken()).isEqualTo("refresh");
        assertThat(result.role()).isEqualTo(UserRole.APPLICANT);
        assertThat(pending.getStatus()).isEqualTo(ApplicantStatus.ACTIVE);
        verify(signupTokenRepository).findAndDelete(signupToken);
        verify(applicantAgreementRepository).save(any(ApplicantAgreement.class));
        verify(refreshTokenRepository).save(publicId, UserRole.APPLICANT, "refresh", ttlMillis);
    }

    @Test
    @DisplayName("회원가입 2단계 - 필수 약관 미동의 시 REQUIRED_AGREEMENT_NOT_ACCEPTED 예외 (토큰 소비 안 함)")
    public void completeSignup_requiredAgreementNotAccepted() {
        // given
        ApplicantAgreementRequestDTO partial = new ApplicantAgreementRequestDTO(
                true, true, true, true, false, true
        );
        ApplicantSignupCompleteRequestDTO request = new ApplicantSignupCompleteRequestDTO(
                "signup-token", partial
        );

        // when & then
        assertThatThrownBy(() -> applicantAuthService.completeSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.REQUIRED_AGREEMENT_NOT_ACCEPTED.defaultMessage);

        verify(signupTokenRepository, never()).findAndDelete(anyString());
        verify(applicantAgreementRepository, never()).save(any(ApplicantAgreement.class));
    }

    @Test
    @DisplayName("회원가입 2단계 - signupToken이 만료/존재하지 않으면 INVALID_SIGNUP_TOKEN 예외")
    public void completeSignup_invalidSignupToken() {
        // given
        String signupToken = "missing-token";
        ApplicantSignupCompleteRequestDTO request = new ApplicantSignupCompleteRequestDTO(
                signupToken, allTrueAgreements()
        );

        when(signupTokenRepository.findAndDelete(signupToken)).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.completeSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_SIGNUP_TOKEN.defaultMessage);

        verify(applicantAgreementRepository, never()).save(any(ApplicantAgreement.class));
    }

    @Test
    @DisplayName("회원가입 2단계 - Applicant가 PENDING이 아니면 INVALID_SIGNUP_TOKEN 예외")
    public void completeSignup_applicantNotPending() {
        // given
        String signupToken = "signup-token";
        String publicId = "applicant-public-id";
        ApplicantSignupCompleteRequestDTO request = new ApplicantSignupCompleteRequestDTO(
                signupToken, allTrueAgreements()
        );

        Applicant active = activeApplicant("active@test.com");
        ReflectionTestUtils.setField(active, "publicId", publicId);

        when(signupTokenRepository.findAndDelete(signupToken)).thenReturn(Optional.of(publicId));
        when(applicantRepository.findByPublicIdAndDeletedFalse(publicId)).thenReturn(Optional.of(active));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.completeSignup(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_SIGNUP_TOKEN.defaultMessage);

        verify(applicantAgreementRepository, never()).save(any(ApplicantAgreement.class));
    }

    @Test
    @DisplayName("로그인 성공 시 현재 tokenVersion으로 access/refresh 토큰을 발급하고 RefreshToken을 저장한다.")
    public void login_success() {
        // given
        allowLoginAttempt("user@test.com");
        String email = "user@test.com";
        String rawPassword = "Pass1234!";
        String publicId = "uuid-applicant-7";
        ApplicantLoginRequestDTO request = new ApplicantLoginRequestDTO(email, rawPassword);

        Applicant applicant = Applicant.builder()
                .email(email)
                .password("encoded")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 7L);

        long tokenVersion = 0L;
        long ttlMillis = 1000L * 60 * 60 * 24 * 14;

        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(applicant));
        when(passwordEncoder.matches(rawPassword, "encoded")).thenReturn(true);
        when(tokenVersionRepository.getCurrentVersion(publicId, UserRole.APPLICANT)).thenReturn(tokenVersion);
        when(jwtTokenProvider.createAccessToken(publicId, UserRole.APPLICANT, tokenVersion)).thenReturn("access");
        when(jwtTokenProvider.createRefreshToken(publicId, UserRole.APPLICANT, tokenVersion)).thenReturn("refresh");
        when(jwtTokenProvider.getRefreshTokenExpirationMillis()).thenReturn(ttlMillis);

        // when
        ApplicantLoginResult result = applicantAuthService.login(request);

        // then
        assertThat(result.accessToken()).isEqualTo("access");
        assertThat(result.refreshToken()).isEqualTo("refresh");
        assertThat(result.role()).isEqualTo(UserRole.APPLICANT);
        verify(refreshTokenRepository).save(publicId, UserRole.APPLICANT, "refresh", ttlMillis);
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("카카오 전용 회원은 연락 이메일을 확인하고 최초 비밀번호를 설정한 뒤 같은 publicId로 로그인한다.")
    void login_afterFirstPasswordSetup_usesSameApplicant() {
        String email = "owner@example.com";
        String publicId = "kakao-applicant";
        String code = "123456";
        String password = "Pass1234!";
        String emailCodeKey = "password-setup:" + publicId + ":" + email;
        Applicant applicant = Applicant.builder().applicantId(7L).publicId(publicId)
                .email(email).status(ApplicantStatus.ACTIVE).build();
        ApplicantKakaoAccount account = ApplicantKakaoAccount.builder().applicant(applicant)
                .kakaoUserId(123L).build();
        var accountService = new KakaoApplicantAccountService(applicantRepository, applicantKakaoAccountRepository,
                emailVerificationRepository, applicantAuthService, passwordEncoder);

        when(applicantRepository.findByPublicIdAndDeletedFalse(publicId)).thenReturn(Optional.of(applicant));
        when(applicantRepository.findByPublicIdAndDeletedFalseForUpdate(publicId)).thenReturn(Optional.of(applicant));
        when(applicantKakaoAccountRepository.findByApplicant_ApplicantId(7L)).thenReturn(Optional.of(account));
        when(codeGenerator.generateCode()).thenReturn(code);
        when(emailVerificationRepository.findCodeByEmail(emailCodeKey)).thenReturn(Optional.of(code));
        when(emailVerificationRepository.incrementAttemptCount(eq(emailCodeKey), any(Duration.class))).thenReturn(1L);
        when(passwordEncoder.encode(password)).thenReturn("encoded");
        allowLoginAttempt(email);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(applicant));
        when(passwordEncoder.matches(password, "encoded")).thenReturn(true);
        when(tokenVersionRepository.getCurrentVersion(publicId, UserRole.APPLICANT)).thenReturn(1L);
        when(jwtTokenProvider.createAccessToken(publicId, UserRole.APPLICANT, 1L)).thenReturn("access");

        accountService.sendPasswordSetupCode(publicId);
        accountService.setupPassword(publicId, new KakaoProfile(123L, "provider@example.com"),
                new ApplicantPasswordSetupRequestDTO("reauth-token", code, password, password));
        ApplicantLoginResult login = applicantAuthService.login(new ApplicantLoginRequestDTO(email, password));

        verify(emailVerificationService).sendVerificationCode(email, code);
        verify(emailVerificationRepository).saveCode(eq(emailCodeKey), eq(code), any(Duration.class));
        verify(emailVerificationRepository).deleteCode(emailCodeKey);
        verify(tokenVersionRepository).increaseVersion(publicId, UserRole.APPLICANT);
        verify(refreshTokenRepository).deleteByPublicId(publicId, UserRole.APPLICANT);
        assertThat(login.accessToken()).isEqualTo("access");
    }

    @Test
    @DisplayName("존재하지 않는 이메일이면 이메일 열거 방지를 위해 INVALID_PASSWORD 예외")
    public void login_applicantNotFound() {
        // given
        allowLoginAttempt("none@test.com");
        ApplicantLoginRequestDTO request = new ApplicantLoginRequestDTO("none@test.com", "Pass1234!");
        when(applicantRepository.findByEmailAndDeletedFalse("none@test.com")).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_PASSWORD.defaultMessage);

        verify(jwtTokenProvider, never()).createAccessToken(anyString(), any(UserRole.class), anyLong());
        verify(refreshTokenRepository, never()).save(anyString(), any(UserRole.class), anyString(), anyLong());
    }

    @Test
    @DisplayName("비밀번호가 일치하지 않으면 INVALID_PASSWORD 예외")
    public void login_invalidPassword() {
        // given
        allowLoginAttempt("user@test.com");
        ApplicantLoginRequestDTO request = new ApplicantLoginRequestDTO("user@test.com", "wrong");
        Applicant applicant = Applicant.builder()
                .email("user@test.com")
                .password("encoded")
                .role(UserRole.APPLICANT)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 1L);

        when(applicantRepository.findByEmailAndDeletedFalse("user@test.com")).thenReturn(Optional.of(applicant));
        when(passwordEncoder.matches("wrong", "encoded")).thenReturn(false);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.INVALID_PASSWORD.defaultMessage);

        verify(jwtTokenProvider, never()).createAccessToken(anyString(), any(UserRole.class), anyLong());
        verify(refreshTokenRepository, never()).save(anyString(), any(UserRole.class), anyString(), anyLong());
    }

    @Test
    @DisplayName("PENDING 상태의 회원이 로그인 시도하면 SIGNUP_NOT_COMPLETED 예외")
    public void login_pendingBlocked() {
        // given
        allowLoginAttempt("pending@test.com");
        ApplicantLoginRequestDTO request = new ApplicantLoginRequestDTO("pending@test.com", "Pass1234!");
        Applicant pending = pendingApplicant("pending@test.com");

        when(applicantRepository.findByEmailAndDeletedFalse("pending@test.com")).thenReturn(Optional.of(pending));
        when(passwordEncoder.matches("Pass1234!", pending.getPassword())).thenReturn(true);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(request))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.SIGNUP_NOT_COMPLETED.defaultMessage);

        verify(jwtTokenProvider, never()).createAccessToken(anyString(), any(UserRole.class), anyLong());
        verify(refreshTokenRepository, never()).save(anyString(), any(UserRole.class), anyString(), anyLong());
    }

    @Test
    @DisplayName("회원탈퇴 성공 시 Applicant를 soft-delete한 뒤, RefreshToken을 지우고 토큰 버전을 올려 기존 액세스 토큰을 무효화한다(#249)")
    public void withdraw_success() {
        // given
        String publicId = "uuid-applicant-5";
        Applicant applicant = Applicant.builder()
                .email("user@test.com")
                .password("encoded")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 5L);

        when(applicantRepository.findByPublicIdAndDeletedFalseForUpdate(publicId)).thenReturn(Optional.of(applicant));
        // 세션 무효화는 엔티티 탈퇴 처리 뒤에 일어난다
        doAnswer(invocation -> {
            assertThat(applicant.isDeleted()).isTrue();
            return null;
        }).when(refreshTokenRepository).deleteByPublicId(publicId, UserRole.APPLICANT);

        // when
        applicantAuthService.withdraw(publicId);

        // then: 리프레시 토큰 삭제 → 토큰 버전 증가 순서다(재발급과 겹칠 때의 틈을 막는 순서)
        InOrder sessionOrder = inOrder(refreshTokenRepository, tokenVersionRepository);
        sessionOrder.verify(refreshTokenRepository).deleteByPublicId(publicId, UserRole.APPLICANT);
        sessionOrder.verify(tokenVersionRepository).increaseVersion(publicId, UserRole.APPLICANT);
        assertThat(applicant.isDeleted()).isTrue();
        assertThat(applicant.getDeletedAt()).isNotNull();
    }

    @Test
    @DisplayName("탈퇴 중 Redis 세션 무효화가 실패하면 예외가 그대로 나가 탈퇴 트랜잭션이 롤백되고, 토큰 버전은 올리지 않는다(#249)")
    public void withdraw_sessionInvalidationFails_propagatesException() {
        // given
        String publicId = "uuid-applicant-6";
        Applicant applicant = Applicant.builder()
                .email("redis-fail@test.com")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 6L);
        when(applicantRepository.findByPublicIdAndDeletedFalseForUpdate(publicId)).thenReturn(Optional.of(applicant));
        doThrow(new IllegalStateException("redis down"))
                .when(refreshTokenRepository).deleteByPublicId(publicId, UserRole.APPLICANT);

        // when & then: 런타임 예외라 @Transactional이 롤백한다
        assertThatThrownBy(() -> applicantAuthService.withdraw(publicId))
                .isInstanceOf(IllegalStateException.class);
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("탈퇴 대상 사용자가 없으면 APPLICANT_NOT_FOUND 예외")
    public void withdraw_applicantNotFound() {
        // given
        String publicId = "uuid-missing";
        when(applicantRepository.findByPublicIdAndDeletedFalseForUpdate(publicId)).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.withdraw(publicId))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.APPLICANT_NOT_FOUND);

        verify(refreshTokenRepository, never()).deleteByPublicId(anyString(), any(UserRole.class));
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("카카오 연결 회원은 기존 탈퇴 경로에서 계정과 세션을 변경하지 않는다")
    void withdraw_linkedKakaoAccount_leavesAccountAndSessionUnchanged() {
        // given
        String publicId = "uuid-kakao-applicant";
        Applicant applicant = Applicant.builder()
                .publicId(publicId)
                .email("kakao@example.com")
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 7L);
        given(applicantRepository.findByPublicIdAndDeletedFalseForUpdate(publicId))
                .willReturn(Optional.of(applicant));
        given(applicantKakaoAccountRepository.existsByApplicant_ApplicantId(7L)).willReturn(true);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.withdraw(publicId))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.KAKAO_WITHDRAWAL_UNAVAILABLE);

        assertThat(applicant.isDeleted()).isFalse();
        assertThat(applicant.getStatus()).isEqualTo(ApplicantStatus.ACTIVE);
        verifyNoInteractions(refreshTokenRepository, tokenVersionRepository);
    }

    @Test
    @DisplayName("카카오 전용 계정에는 비밀번호 재설정 메일을 발송하지 않는다")
    void sendPasswordResetCode_withoutLocalPassword_doesNotSend() {
        String email = "kakao@example.com";
        Applicant applicant = Applicant.builder().email(email).status(ApplicantStatus.ACTIVE).build();
        given(applicantRepository.findByEmailAndDeletedFalse(email)).willReturn(Optional.of(applicant));

        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));

        verifyNoInteractions(emailVerificationRepository, emailVerificationService);
    }

    // ----------- sendPasswordResetCode -----------

    @Test
    @DisplayName("sendPasswordResetCode: ACTIVE 계정이 존재하면 코드 저장 및 인증번호 발송을 수행한다")
    void sendPasswordResetCode_activeAccount_sendsCode() {
        // given
        String email = "reset@example.com";
        given(applicantRepository.findByEmailAndDeletedFalse(email))
                .willReturn(Optional.of(activeApplicant(email)));
        given(codeGenerator.generateCode()).willReturn("123456");

        // when
        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository).saveCode(eq(email), eq("123456"), any(Duration.class));
        verify(emailVerificationService).sendVerificationCode(email, "123456");
    }

    @Test
    @DisplayName("sendPasswordResetCode: 가입되지 않은 이메일이면 이메일 열거 방지를 위해 발송 없이 성공 반환한다")
    void sendPasswordResetCode_unregisteredEmail_doesNotSend() {
        // given
        String email = "reset@example.com";
        given(applicantRepository.findByEmailAndDeletedFalse(email))
                .willReturn(Optional.empty());

        // when
        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
        verify(emailVerificationRepository, never()).saveCode(anyString(), anyString(), any(Duration.class));
        verify(codeGenerator, never()).generateCode();
    }

    @Test
    @DisplayName("sendPasswordResetCode: PENDING 계정만 있으면 ACTIVE가 아니므로 발송하지 않는다")
    void sendPasswordResetCode_pendingAccount_doesNotSend() {
        // given
        String email = "reset@example.com";
        given(applicantRepository.findByEmailAndDeletedFalse(email))
                .willReturn(Optional.of(pendingApplicant(email)));

        // when
        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
        verify(codeGenerator, never()).generateCode();
    }

    // ----------- changePassword -----------

    @Test
    @DisplayName("changePassword: 정상 요청이면 토큰을 소비하고 새 비밀번호를 인코딩해 갱신한다")
    void changePassword_success() {
        // given
        String email = "reset@example.com";
        ApplicantPasswordChangeRequestDTO request = new ApplicantPasswordChangeRequestDTO(
                email, "verification-token", "Pass1234!", "Pass1234!"
        );
        given(emailVerificationRepository.findAndDeleteVerifiedToken("verification-token"))
                .willReturn(Optional.of(email));
        Applicant applicant = activeApplicant(email);
        given(applicantRepository.findByEmailAndDeletedFalse(email))
                .willReturn(Optional.of(applicant));
        given(passwordEncoder.encode("Pass1234!")).willReturn("encoded-new");

        // when
        applicantAuthService.changePassword(request);

        // then
        verify(emailVerificationRepository, times(1)).findAndDeleteVerifiedToken("verification-token");
        verify(passwordEncoder).encode("Pass1234!");
        assertThat(applicant.getPassword()).isEqualTo("encoded-new");
        verify(tokenVersionRepository).increaseVersion(applicant.getPublicId(), UserRole.APPLICANT);
        verify(refreshTokenRepository).deleteByPublicId(applicant.getPublicId(), UserRole.APPLICANT);
    }

    @Test
    @DisplayName("changePassword: 인증 토큰이 존재하지 않으면 EMAIL_NOT_VERIFIED 예외가 발생한다")
    void changePassword_tokenNotFound_throwsEmailNotVerified() {
        // given
        ApplicantPasswordChangeRequestDTO request = new ApplicantPasswordChangeRequestDTO(
                "reset@example.com", "invalid-token", "Pass1234!", "Pass1234!"
        );
        given(emailVerificationRepository.findAndDeleteVerifiedToken("invalid-token"))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changePassword(request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.EMAIL_NOT_VERIFIED);

        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    @DisplayName("changePassword: 토큰의 이메일과 요청 이메일이 다르면 EMAIL_NOT_VERIFIED 예외가 발생한다")
    void changePassword_emailMismatch_throwsEmailNotVerified() {
        // given
        ApplicantPasswordChangeRequestDTO request = new ApplicantPasswordChangeRequestDTO(
                "reset@example.com", "verification-token", "Pass1234!", "Pass1234!"
        );
        given(emailVerificationRepository.findAndDeleteVerifiedToken("verification-token"))
                .willReturn(Optional.of("other@example.com"));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changePassword(request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.EMAIL_NOT_VERIFIED);

        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    @DisplayName("changePassword: 새 비밀번호와 확인값이 다르면 PASSWORD_CONFIRM_NOT_MATCH 예외가 발생한다")
    void changePassword_confirmMismatch_throwsPasswordConfirmNotMatch() {
        // given
        ApplicantPasswordChangeRequestDTO request = new ApplicantPasswordChangeRequestDTO(
                "reset@example.com", "verification-token", "Pass1234!", "Different1!"
        );

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changePassword(request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.PASSWORD_CONFIRM_NOT_MATCH);

        verify(emailVerificationRepository, never()).findAndDeleteVerifiedToken(anyString());
        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    @DisplayName("changePassword: ACTIVE 상태의 구직자가 없으면 APPLICANT_NOT_FOUND 예외가 발생한다")
    void changePassword_noActiveApplicant_throwsApplicantNotFound() {
        // given
        String email = "reset@example.com";
        ApplicantPasswordChangeRequestDTO request = new ApplicantPasswordChangeRequestDTO(
                email, "verification-token", "Pass1234!", "Pass1234!"
        );
        given(emailVerificationRepository.findAndDeleteVerifiedToken("verification-token"))
                .willReturn(Optional.of(email));
        given(applicantRepository.findByEmailAndDeletedFalse(email))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changePassword(request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.APPLICANT_NOT_FOUND);

        verify(passwordEncoder, never()).encode(anyString());
    }

    // ----------- verifyCurrentPassword -----------

    @Test
    @DisplayName("verifyCurrentPassword: 현재 비밀번호가 일치하면 재인증 토큰을 발급하고 비밀번호는 변경하지 않는다")
    void verifyCurrentPassword_success() {
        // given
        String publicId = "uuid-applicant-9";
        Applicant applicant = Applicant.builder()
                .email("me@test.com")
                .password("encoded-old")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 9L);

        ApplicantPasswordVerifyRequestDTO request = new ApplicantPasswordVerifyRequestDTO("OldPass1234!");
        given(applicantProvider.findByPublicId(publicId)).willReturn(applicant);
        given(passwordEncoder.matches("OldPass1234!", "encoded-old")).willReturn(true);

        // when
        ApplicantPasswordVerifyResponseDTO response = applicantAuthService.verifyCurrentPassword(publicId, request);

        // then
        assertThat(response.reauthToken()).isNotBlank();
        verify(passwordEncoder).matches("OldPass1234!", "encoded-old");
        verify(passwordReauthTokenRepository).save(eq(response.reauthToken()), eq(publicId), any(Duration.class));
        verify(passwordEncoder, never()).encode(anyString());
        assertThat(applicant.getPassword()).isEqualTo("encoded-old");
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
        verify(refreshTokenRepository, never()).deleteByPublicId(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("verifyCurrentPassword: 현재 비밀번호가 일치하지 않으면 INVALID_CURRENT_PASSWORD 예외 (토큰 발급 없음)")
    void verifyCurrentPassword_wrongCurrentPassword_throwsInvalidCurrentPassword() {
        // given
        String publicId = "uuid-applicant-9";
        Applicant applicant = Applicant.builder()
                .email("me@test.com")
                .password("encoded-old")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 9L);

        ApplicantPasswordVerifyRequestDTO request = new ApplicantPasswordVerifyRequestDTO("WrongOld1!");
        given(applicantProvider.findByPublicId(publicId)).willReturn(applicant);
        given(passwordEncoder.matches("WrongOld1!", "encoded-old")).willReturn(false);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyCurrentPassword(publicId, request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.INVALID_CURRENT_PASSWORD);

        verify(passwordReauthTokenRepository, never()).save(anyString(), anyString(), any(Duration.class));
    }

    // ----------- changeMyPassword -----------

    @Test
    @DisplayName("changeMyPassword: 재인증 토큰을 소비하고 새 비밀번호를 인코딩해 갱신한 뒤 기존 세션/토큰을 무효화한다")
    void changeMyPassword_success() {
        // given
        String publicId = "uuid-applicant-9";
        Applicant applicant = Applicant.builder()
                .email("me@test.com")
                .password("encoded-old")
                .role(UserRole.APPLICANT)
                .publicId(publicId)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 9L);

        ApplicantPasswordUpdateRequestDTO request = new ApplicantPasswordUpdateRequestDTO(
                "reauth-token", "Pass1234!", "Pass1234!"
        );
        given(passwordReauthTokenRepository.findAndDelete("reauth-token")).willReturn(Optional.of(publicId));
        given(applicantProvider.findByPublicId(publicId)).willReturn(applicant);
        given(passwordEncoder.encode("Pass1234!")).willReturn("encoded-new");

        // when
        applicantAuthService.changeMyPassword(publicId, request);

        // then
        verify(passwordReauthTokenRepository).findAndDelete("reauth-token");
        verify(passwordEncoder).encode("Pass1234!");
        assertThat(applicant.getPassword()).isEqualTo("encoded-new");
        verify(tokenVersionRepository).increaseVersion(publicId, UserRole.APPLICANT);
        verify(refreshTokenRepository).deleteByPublicId(publicId, UserRole.APPLICANT);
    }

    @Test
    @DisplayName("changeMyPassword: 재인증 토큰이 만료/존재하지 않으면 INVALID_PASSWORD_REAUTH_TOKEN 예외 (인코딩/갱신 없음)")
    void changeMyPassword_reauthTokenNotFound_throwsInvalidReauthToken() {
        // given
        String publicId = "uuid-applicant-9";
        ApplicantPasswordUpdateRequestDTO request = new ApplicantPasswordUpdateRequestDTO(
                "expired-token", "Pass1234!", "Pass1234!"
        );
        given(passwordReauthTokenRepository.findAndDelete("expired-token")).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changeMyPassword(publicId, request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.INVALID_PASSWORD_REAUTH_TOKEN);

        verify(applicantProvider, never()).findByPublicId(anyString());
        verify(passwordEncoder, never()).encode(anyString());
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
        verify(refreshTokenRepository, never()).deleteByPublicId(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("changeMyPassword: 재인증 토큰의 대상이 현재 세션과 다르면 INVALID_PASSWORD_REAUTH_TOKEN 예외 (인코딩/갱신 없음)")
    void changeMyPassword_reauthTokenPublicIdMismatch_throwsInvalidReauthToken() {
        // given
        String publicId = "uuid-applicant-9";
        ApplicantPasswordUpdateRequestDTO request = new ApplicantPasswordUpdateRequestDTO(
                "reauth-token", "Pass1234!", "Pass1234!"
        );
        given(passwordReauthTokenRepository.findAndDelete("reauth-token")).willReturn(Optional.of("uuid-other-user"));

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changeMyPassword(publicId, request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.INVALID_PASSWORD_REAUTH_TOKEN);

        verify(applicantProvider, never()).findByPublicId(anyString());
        verify(passwordEncoder, never()).encode(anyString());
        verify(tokenVersionRepository, never()).increaseVersion(anyString(), any(UserRole.class));
        verify(refreshTokenRepository, never()).deleteByPublicId(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("changeMyPassword: 새 비밀번호와 확인값이 다르면 PASSWORD_CONFIRM_NOT_MATCH 예외 (토큰 소비 이전 차단)")
    void changeMyPassword_confirmMismatch_throwsPasswordConfirmNotMatch() {
        // given
        ApplicantPasswordUpdateRequestDTO request = new ApplicantPasswordUpdateRequestDTO(
                "reauth-token", "Pass1234!", "Different1!"
        );

        // when & then
        assertThatThrownBy(() -> applicantAuthService.changeMyPassword("uuid-applicant-9", request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(ErrorCode.PASSWORD_CONFIRM_NOT_MATCH);

        verify(passwordReauthTokenRepository, never()).findAndDelete(anyString());
        verify(applicantProvider, never()).findByPublicId(anyString());
        verify(passwordEncoder, never()).encode(anyString());
    }

    private static ApplicantAgreementRequestDTO allTrueAgreements() {
        return new ApplicantAgreementRequestDTO(true, true, true, true, true, true);
    }

    // ----------- #174 정책 A: 인증 시도 횟수 -----------

    @Test
    @DisplayName("정책A: 인증번호 확인 시 시도 카운터를 30분 TTL로 증가시킨다")
    void verifyEmailCode_incrementsAttemptCountWith30MinuteTtl() {
        // given
        String email = "user@test.com";
        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.of("999999"));
        when(emailVerificationRepository.incrementAttemptCount(eq(email), any(Duration.class))).thenReturn(1L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(new ApplicantEmailVerifyRequestDTO(email, "111111")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.INVALID_VERIFICATION_CODE);

        verify(emailVerificationRepository).incrementAttemptCount(email, Duration.ofMinutes(30));
    }

    @Test
    @DisplayName("정책A: 한도를 넘긴 뒤 재발송해도 카운터가 유지되어 새 코드로도 TOO_MANY_VERIFICATION_ATTEMPTS가 난다")
    void resendAfterTooManyAttempts_doesNotResetAttemptCount() {
        // given
        String email = "user@test.com";
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(codeGenerator.generateCode()).thenReturn("123456");
        when(emailVerificationRepository.findCodeByEmail(email)).thenReturn(Optional.of("123456"));
        // 재발송 후에도 카운터가 이어져 6번째 시도가 된다
        when(emailVerificationRepository.incrementAttemptCount(eq(email), any(Duration.class))).thenReturn(6L);

        // when
        applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email));

        // then: 올바른 새 코드를 넣어도 차단된다
        assertThatThrownBy(() -> applicantAuthService.verifyEmailCode(new ApplicantEmailVerifyRequestDTO(email, "123456")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_VERIFICATION_ATTEMPTS);

        verify(emailVerificationRepository, never()).deleteAttemptCount(anyString());
        verify(emailVerificationRepository, never()).saveVerifiedToken(anyString(), anyString(), any(Duration.class));
    }

    // ----------- #174 정책 B: 발송 횟수 제한 -----------

    @Test
    @DisplayName("정책B: 발송 시 이메일 기준 1분/1시간 카운터를 각 TTL로 증가시킨다")
    void sendEmailCode_incrementsSendCounters() {
        // given
        String email = "user@test.com";
        when(emailSendLimitRepository.incrementMinuteCount(email, Duration.ofMinutes(1))).thenReturn(1L);
        when(emailSendLimitRepository.incrementHourCount(email, Duration.ofHours(1))).thenReturn(1L);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(codeGenerator.generateCode()).thenReturn("123456");

        // when
        applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailSendLimitRepository).incrementMinuteCount(email, Duration.ofMinutes(1));
        verify(emailSendLimitRepository).incrementHourCount(email, Duration.ofHours(1));
        verify(emailVerificationService).sendVerificationCode(email, "123456");
    }

    @Test
    @DisplayName("정책B: 1분 안에 두 번째 발송이면 가입 여부 확인 전에 TOO_MANY_EMAIL_REQUESTS 예외")
    void sendEmailCode_minuteLimitExceeded() {
        // given
        String email = "user@test.com";
        when(emailSendLimitRepository.incrementMinuteCount(email, Duration.ofMinutes(1))).thenReturn(2L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_EMAIL_REQUESTS);

        verifyNoInteractions(applicantRepository, codeGenerator, emailVerificationService);
        verify(emailSendLimitRepository, never()).incrementHourCount(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("정책B: 1시간 안에 여섯 번째 발송이면 TOO_MANY_EMAIL_REQUESTS 예외")
    void sendEmailCode_hourLimitExceeded() {
        // given
        String email = "user@test.com";
        when(emailSendLimitRepository.incrementMinuteCount(email, Duration.ofMinutes(1))).thenReturn(1L);
        when(emailSendLimitRepository.incrementHourCount(email, Duration.ofHours(1))).thenReturn(6L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_EMAIL_REQUESTS);

        verifyNoInteractions(applicantRepository, codeGenerator, emailVerificationService);
    }

    @Test
    @DisplayName("정책B: 1시간 안에 다섯 번째 발송까지는 허용한다")
    void sendEmailCode_fifthSendInHourAllowed() {
        // given
        String email = "user@test.com";
        when(emailSendLimitRepository.incrementMinuteCount(email, Duration.ofMinutes(1))).thenReturn(1L);
        when(emailSendLimitRepository.incrementHourCount(email, Duration.ofHours(1))).thenReturn(5L);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        when(codeGenerator.generateCode()).thenReturn("123456");

        // when
        applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailVerificationService).sendVerificationCode(email, "123456");
    }

    @Test
    @DisplayName("정책B: 비밀번호 재설정 발송 제한은 가입 이메일과 미가입 이메일에 똑같이 TOO_MANY_EMAIL_REQUESTS로 나간다")
    void sendPasswordResetCode_limitExceeded_sameForRegisteredAndUnregistered() {
        // given
        String registered = "reset@example.com";
        String unregistered = "none@example.com";
        when(emailSendLimitRepository.incrementMinuteCount(anyString(), eq(Duration.ofMinutes(1)))).thenReturn(2L);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(registered)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_EMAIL_REQUESTS);
        assertThatThrownBy(() -> applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(unregistered)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_EMAIL_REQUESTS);

        // 가입 여부를 조회하기 전에 막는다
        verifyNoInteractions(applicantRepository, codeGenerator, emailVerificationService);
    }

    @Test
    @DisplayName("정책B: 비밀번호 재설정 1시간 6번째 발송은 가입·미가입 모두 가입 여부 조회 전에 TOO_MANY_EMAIL_REQUESTS로 거절한다")
    void sendPasswordResetCode_hourLimitExceeded_sameForRegisteredAndUnregistered() {
        // given
        given(emailSendLimitRepository.incrementMinuteCount(anyString(), eq(Duration.ofMinutes(1)))).willReturn(1L);
        given(emailSendLimitRepository.incrementHourCount(anyString(), eq(Duration.ofHours(1)))).willReturn(6L);

        // when & then
        for (String email : new String[]{"reset@example.com", "none@example.com"}) {
            assertThatThrownBy(() -> applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email)))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.TOO_MANY_EMAIL_REQUESTS);
        }

        verifyNoInteractions(applicantRepository, codeGenerator, emailVerificationService);
    }

    @Test
    @DisplayName("정책B: 미가입 이메일의 비밀번호 재설정 요청도 발송 카운터를 증가시킨다")
    void sendPasswordResetCode_unregisteredEmail_countsSend() {
        // given
        String email = "none@example.com";
        when(emailSendLimitRepository.incrementMinuteCount(email, Duration.ofMinutes(1))).thenReturn(1L);
        when(emailSendLimitRepository.incrementHourCount(email, Duration.ofHours(1))).thenReturn(1L);
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());

        // when
        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verify(emailSendLimitRepository).incrementMinuteCount(email, Duration.ofMinutes(1));
        verify(emailSendLimitRepository).incrementHourCount(email, Duration.ofHours(1));
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
    }

    @Test
    @DisplayName("정책B: 테스트 도메인 이메일은 발송 제한을 적용하지 않는다")
    void sendCode_testBypassEmail_skipsSendLimit() {
        // given
        String email = "qa@weiver.test";
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.of(activeApplicant(email)));

        // when
        applicantAuthService.sendPasswordResetCode(new ApplicantEmailSendRequestDTO(email));
        when(applicantRepository.findByEmailAndDeletedFalse(email)).thenReturn(Optional.empty());
        applicantAuthService.sendEmailCode(new ApplicantEmailSendRequestDTO(email));

        // then
        verifyNoInteractions(emailSendLimitRepository);
        verify(emailVerificationService, never()).sendVerificationCode(anyString(), anyString());
    }

    // ----------- #174 정책 C: 로그인 시도 제한 -----------

    @Test
    @DisplayName("정책C: 시도 허용 확인이 차단을 돌려주면 계정 조회·비밀번호 비교·카운터 삭제 없이 TOO_MANY_LOGIN_ATTEMPTS 예외")
    void login_blocked() {
        // given
        String email = "user@test.com";
        given(loginAttemptRepository.tryAcquire(email, UserRole.APPLICANT, 5, Duration.ofMinutes(15), Duration.ofMinutes(15)))
                .willReturn(false);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(new ApplicantLoginRequestDTO(email, "Pass1234!")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS);

        verifyNoInteractions(applicantRepository, passwordEncoder, jwtTokenProvider, refreshTokenRepository);
        verify(loginAttemptRepository, never()).clearAttempts(anyString(), any(UserRole.class));
    }

    @Test
    @DisplayName("정책C: 계정이 없으면 시도 확인 한 번 외에 추가 Redis 호출 없이 INVALID_PASSWORD 예외")
    void login_applicantNotFound_noExtraRedisCall() {
        // given
        String email = "none@test.com";
        allowLoginAttempt(email);
        given(applicantRepository.findByEmailAndDeletedFalse(email)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(new ApplicantLoginRequestDTO(email, "Pass1234!")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.INVALID_PASSWORD);

        verify(loginAttemptRepository).tryAcquire(email, UserRole.APPLICANT, 5, Duration.ofMinutes(15), Duration.ofMinutes(15));
        verifyNoMoreInteractions(loginAttemptRepository);
    }

    @Test
    @DisplayName("정책C: 비밀번호가 틀리면 시도 확인 한 번 외에 추가 Redis 호출 없이 INVALID_PASSWORD 예외")
    void login_invalidPassword_noExtraRedisCall() {
        // given
        String email = "user@test.com";
        allowLoginAttempt(email);
        given(applicantRepository.findByEmailAndDeletedFalse(email)).willReturn(Optional.of(activeApplicant(email)));
        given(passwordEncoder.matches("wrong", "encoded")).willReturn(false);

        // when & then
        assertThatThrownBy(() -> applicantAuthService.login(new ApplicantLoginRequestDTO(email, "wrong")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.INVALID_PASSWORD);

        verify(loginAttemptRepository).tryAcquire(email, UserRole.APPLICANT, 5, Duration.ofMinutes(15), Duration.ofMinutes(15));
        verifyNoMoreInteractions(loginAttemptRepository);
    }

    @Test
    @DisplayName("정책C: 로그인에 성공하면 시도 카운터를 지운다")
    void login_success_clearsAttempts() {
        // given
        String email = "user@test.com";
        allowLoginAttempt(email);
        given(applicantRepository.findByEmailAndDeletedFalse(email)).willReturn(Optional.of(activeApplicant(email)));
        given(passwordEncoder.matches("Pass1234!", "encoded")).willReturn(true);

        // when
        applicantAuthService.login(new ApplicantLoginRequestDTO(email, "Pass1234!"));

        // then
        verify(loginAttemptRepository).clearAttempts(email, UserRole.APPLICANT);
    }

    @Test
    @DisplayName("정책C: 차례로 요청하면 1~5번째는 비밀번호를 검사하고 6번째는 비밀번호가 맞아도 429로 거절한다")
    void login_sequentialBoundary_sixthRejectedEvenWithCorrectPassword() {
        // given: 저장소는 1~5번째 허용, 6번째 차단을 돌려준다 (실제 스크립트 동작은 LoginAttemptRepositoryTest가 증명)
        String email = "user@test.com";
        given(loginAttemptRepository.tryAcquire(email, UserRole.APPLICANT, 5, Duration.ofMinutes(15), Duration.ofMinutes(15)))
                .willReturn(true, true, true, true, true, false);
        given(applicantRepository.findByEmailAndDeletedFalse(email)).willReturn(Optional.of(activeApplicant(email)));
        given(passwordEncoder.matches("wrong", "encoded")).willReturn(false);

        // when & then: 1~5번째는 비밀번호 검사 후 INVALID_PASSWORD
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThatThrownBy(() -> applicantAuthService.login(new ApplicantLoginRequestDTO(email, "wrong")))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.INVALID_PASSWORD);
        }

        // 6번째는 올바른 비밀번호여도 비밀번호 검사 없이 차단
        assertThatThrownBy(() -> applicantAuthService.login(new ApplicantLoginRequestDTO(email, "Pass1234!")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS);

        verify(passwordEncoder, times(5)).matches(anyString(), anyString());
        verify(passwordEncoder, never()).matches("Pass1234!", "encoded");
        verify(loginAttemptRepository, never()).clearAttempts(anyString(), any(UserRole.class));
    }

    private void allowLoginAttempt(String email) {
        given(loginAttemptRepository.tryAcquire(email, UserRole.APPLICANT, 5, Duration.ofMinutes(15), Duration.ofMinutes(15)))
                .willReturn(true);
    }

    private static Applicant activeApplicant(String email) {
        Applicant applicant = Applicant.builder()
                .email(email)
                .password("encoded")
                .role(UserRole.APPLICANT)
                .status(ApplicantStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 10L);
        return applicant;
    }

    private static Applicant pendingApplicant(String email) {
        Applicant applicant = Applicant.builder()
                .email(email)
                .password("encoded-old")
                .role(UserRole.APPLICANT)
                .status(ApplicantStatus.PENDING)
                .build();
        ReflectionTestUtils.setField(applicant, "applicantId", 20L);
        return applicant;
    }
}
