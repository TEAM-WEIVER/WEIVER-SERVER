package com.weiver.auth.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.service.ApplicantWithdrawalDataService;
import com.weiver.applicant.type.ApplicantStatus;
import com.weiver.auth.domain.ApplicantKakaoAccount;
import com.weiver.auth.repository.ApplicantKakaoAccountRepository;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
@Transactional
@RequiredArgsConstructor
public class ApplicantAccountRemovalService {

    private final ApplicantRepository applicants;
    private final ApplicantKakaoAccountRepository links;
    private final KakaoOAuthClient kakao;
    private final ApplicantAuthService auth;
    private final ApplicantWithdrawalDataService withdrawalData;

    public boolean unlinkKakao(String publicId) {
        Applicant applicant = lockActiveApplicant(publicId);
        ApplicantKakaoAccount link = findLink(applicant).orElse(null);
        if (link == null) {
            return false;
        }
        if (!applicant.hasLocalPassword()) {
            throw new BusinessException(ErrorCode.KAKAO_PASSWORD_REQUIRED);
        }
        kakao.unlink(link.getKakaoUserId());
        removeLink(applicant, link);
        return true;
    }

    public void withdraw(String publicId) {
        Applicant applicant = lockActiveApplicant(publicId);
        findLink(applicant).ifPresent(link -> {
            kakao.unlink(link.getKakaoUserId());
            links.delete(link);
        });
        purge(applicant);
    }

    public void handleKakaoUnlink(Long kakaoUserId, LocalDateTime receivedAt) {
        links.lockKakaoUser(kakaoUserId);
        ApplicantKakaoAccount observed = links.findByKakaoUserId(kakaoUserId).orElse(null);
        if (observed == null) {
            return;
        }
        Applicant applicant = applicants.findByIdAndDeletedFalseForUpdate(observed.getApplicant().getApplicantId())
                .filter(this::isActiveApplicant)
                .orElse(null);
        if (applicant == null) {
            return;
        }
        ApplicantKakaoAccount current = findLink(applicant)
                .filter(link -> link.getId().equals(observed.getId()))
                .orElse(null);
        // 수동 재처리도 최초 수신 시각을 사용해 수신 이후 연결된 회원을 보호한다.
        // 웹훅에 발생 시각이 없으므로 현재 카카오 연결 상태도 확인한다.
        if (current == null || !current.getCreateTime().isBefore(receivedAt) || kakao.isConnected(kakaoUserId)) {
            return;
        }
        if (applicant.hasLocalPassword()) {
            removeLink(applicant, current);
        } else {
            links.delete(current);
            purge(applicant);
        }
    }

    private Applicant lockActiveApplicant(String publicId) {
        return applicants.findByPublicIdAndDeletedFalseForUpdate(publicId)
                .filter(this::isActiveApplicant)
                .orElseThrow(() -> new BusinessException(ErrorCode.APPLICANT_NOT_FOUND));
    }

    private boolean isActiveApplicant(Applicant applicant) {
        return applicant.getRole() == UserRole.APPLICANT && applicant.getStatus() == ApplicantStatus.ACTIVE;
    }

    private Optional<ApplicantKakaoAccount> findLink(Applicant applicant) {
        return links.findByApplicant_ApplicantId(applicant.getApplicantId());
    }

    private void removeLink(Applicant applicant, ApplicantKakaoAccount link) {
        links.delete(link);
        links.flush();
        auth.invalidateSessions(applicant);
    }

    private void purge(Applicant applicant) {
        withdrawalData.purge(applicant);
        auth.invalidateSessions(applicant);
    }
}
