package com.weiver.auth.controller;

import com.weiver.auth.service.KakaoOAuthProperties;
import com.weiver.auth.service.KakaoUnlinkInboxService;
import com.weiver.global.config.WhiteListConfig;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

@RestController
@RequiredArgsConstructor
public class KakaoUnlinkWebhookController {

    private static final String INCOMPLETE_SIGN_UP = "INCOMPLETE_SIGN_UP";
    private static final Set<String> REFERRER_TYPES = Set.of(
            "ACCOUNT_DELETE", "FORCED_ACCOUNT_DELETE", "UNLINK_FROM_ADMIN", "UNLINK_FROM_APPS", INCOMPLETE_SIGN_UP);

    private final KakaoOAuthProperties properties;
    private final KakaoUnlinkInboxService inbox;

    @PostMapping(path = WhiteListConfig.KAKAO_UNLINK_WEBHOOK_PATH, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Void> unlink(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody MultiValueMap<String, String> form
    ) {
        verifyAuthorization(authorization);

        if (!properties.appId().equals(requireSingleValue(form, "app_id"))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        Long kakaoUserId = parseUserId(requireSingleValue(form, "user_id"));
        String referrerType = requireSingleValue(form, "referrer_type");
        if (!REFERRER_TYPES.contains(referrerType)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        if (!INCOMPLETE_SIGN_UP.equals(referrerType)) {
            inbox.accept(kakaoUserId);
        }
        return ResponseEntity.ok().build();
    }

    private void verifyAuthorization(String authorization) {
        if (!StringUtils.hasText(properties.primaryAdminKey()) || !StringUtils.hasText(properties.appId())) {
            throw new BusinessException(ErrorCode.KAKAO_OAUTH_UNAVAILABLE);
        }
        String expected = "KakaoAK " + properties.primaryAdminKey();
        if (authorization == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
    }

    private static String requireSingleValue(MultiValueMap<String, String> form, String name) {
        var values = form.get(name);
        if (values == null || values.size() != 1 || !StringUtils.hasText(values.getFirst())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        return values.getFirst();
    }

    private static Long parseUserId(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
    }
}
