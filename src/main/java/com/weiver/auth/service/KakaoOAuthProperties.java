package com.weiver.auth.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.net.URI;

@ConfigurationProperties(prefix = "auth.kakao")
public record KakaoOAuthProperties(
        String clientId,
        String clientSecret,
        URI redirectUri,
        URI frontendReturnUri,
        URI localFrontendReturnUri,
        String appId,
        String adminKey,
        String primaryAdminKey
) {
    void requireLoginConfiguration() {
        if (!StringUtils.hasText(clientId) || !StringUtils.hasText(clientSecret)
                || !isBrowserUri(redirectUri) || !isBrowserUri(frontendReturnUri)
                || redirectUri.getQuery() != null || frontendReturnUri.getQuery() != null) {
            throw new BusinessException(ErrorCode.KAKAO_OAUTH_UNAVAILABLE);
        }
    }

    boolean isLocalOrigin(String origin) {
        return origin != null && isBrowserUri(localFrontendReturnUri) && localFrontendReturnUri.getQuery() == null
                && origin.equals(localFrontendReturnUri.getScheme() + "://" + localFrontendReturnUri.getRawAuthority());
    }

    String requireAdminAuthorization() {
        if (!StringUtils.hasText(adminKey)) {
            throw new BusinessException(ErrorCode.KAKAO_OAUTH_UNAVAILABLE);
        }
        return "KakaoAK " + adminKey;
    }

    @Override
    public String toString() {
        return "KakaoOAuthProperties";
    }

    private static boolean isBrowserUri(URI uri) {
        return uri != null && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                && ("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()))));
    }
}
