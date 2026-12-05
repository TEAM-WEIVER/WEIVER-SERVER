package com.weiver.auth.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.auth.dto.KakaoProfile;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
@EnableConfigurationProperties(KakaoOAuthProperties.class)
public class KakaoOAuthClient {

    private static final String AUTHORIZE_URL = "https://kauth.kakao.com/oauth/authorize";
    private static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";
    private static final String USER_INFO_URL = "https://kapi.kakao.com/v2/user/me";
    private static final String UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";
    private static final int NOT_REGISTERED_USER_CODE = -101;
    private static final MediaType ADMIN_FORM_CONTENT_TYPE = new MediaType(MediaType.APPLICATION_FORM_URLENCODED,
            StandardCharsets.UTF_8);

    private final KakaoOAuthProperties properties;
    private final RestClient restClient;
    private final RestClient adminRestClient;

    @Autowired
    public KakaoOAuthClient(KakaoOAuthProperties properties) {
        this(properties, createClient(Duration.ofSeconds(3), Duration.ofSeconds(5)),
                createClient(Duration.ofSeconds(1), Duration.ofSeconds(2)));
    }

    KakaoOAuthClient(KakaoOAuthProperties properties, RestClient restClient) {
        this(properties, restClient, restClient);
    }

    private KakaoOAuthClient(KakaoOAuthProperties properties, RestClient restClient, RestClient adminRestClient) {
        this.properties = properties;
        this.restClient = restClient;
        this.adminRestClient = adminRestClient;
    }

    public URI authorizationUri(String state, boolean reauthenticate) {
        properties.requireLoginConfiguration();
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
                .queryParam("response_type", "code")
                .queryParam("client_id", properties.clientId())
                .queryParam("redirect_uri", properties.redirectUri().toString())
                .queryParam("state", state);
        if (reauthenticate) {
            uri.queryParam("prompt", "login");
        }
        return uri.build().encode().toUri();
    }

    public KakaoProfile fetchUser(String code) {
        properties.requireLoginConfiguration();
        var body = new LinkedMultiValueMap<String, String>();
        body.add("grant_type", "authorization_code");
        body.add("client_id", properties.clientId());
        body.add("client_secret", properties.clientSecret());
        body.add("redirect_uri", properties.redirectUri().toString());
        body.add("code", code);

        try {
            TokenResponse token = restClient.post().uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(body).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw providerError();
                    })
                    .body(TokenResponse.class);
            if (token == null || !StringUtils.hasText(token.accessToken())) {
                throw providerError();
            }

            URI userInfoUri = UriComponentsBuilder.fromUriString(USER_INFO_URL)
                    .queryParam("property_keys", "[\"kakao_account.email\"]")
                    .build().encode().toUri();
            UserResponse user = restClient.get().uri(userInfoUri)
                    .headers(headers -> headers.setBearerAuth(token.accessToken()))
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw providerError();
                    })
                    .body(UserResponse.class);
            if (user == null || user.id() == null || user.id() <= 0) {
                throw providerError();
            }
            return new KakaoProfile(user.id(), user.account() == null ? null : user.account().verifiedEmail());
        } catch (RestClientException e) {
            throw providerError();
        }
    }

    public void unlink(long kakaoUserId) {
        var body = new LinkedMultiValueMap<String, String>();
        body.add("target_id_type", "user_id");
        body.add("target_id", Long.toString(kakaoUserId));

        callAdminApi(adminRestClient.post().uri(UNLINK_URL)
                .contentType(ADMIN_FORM_CONTENT_TYPE)
                .body(body), kakaoUserId);
    }

    public boolean isConnected(long kakaoUserId) {
        URI uri = UriComponentsBuilder.fromUriString(USER_INFO_URL)
                .queryParam("target_id_type", "user_id")
                .queryParam("target_id", kakaoUserId)
                .queryParam("property_keys", "[\"has_signed_up\"]")
                .build().encode().toUri();

        return callAdminApi(adminRestClient.get().uri(uri)
                .header(HttpHeaders.CONTENT_TYPE, ADMIN_FORM_CONTENT_TYPE.toString()), kakaoUserId);
    }

    private boolean callAdminApi(RestClient.RequestHeadersSpec<?> requestSpec, long kakaoUserId) {
        try {
            return requestSpec.header(HttpHeaders.AUTHORIZATION, properties.requireAdminAuthorization())
                    .exchange((request, response) -> {
                        if (response.getStatusCode().is2xxSuccessful()) {
                            UserIdResponse user = response.bodyTo(UserIdResponse.class);
                            if (user != null && Long.valueOf(kakaoUserId).equals(user.id())) {
                                return true;
                            }
                        } else if (response.getStatusCode().isSameCodeAs(HttpStatus.BAD_REQUEST)) {
                            ProviderErrorResponse error = response.bodyTo(ProviderErrorResponse.class);
                            if (error != null && Integer.valueOf(NOT_REGISTERED_USER_CODE).equals(error.code())) {
                                return false;
                            }
                        }
                        throw providerError();
                    });
        } catch (RestClientException e) {
            throw providerError();
        }
    }

    private static RestClient createClient(Duration connectTimeout, Duration readTimeout) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(factory).build();
    }

    private static BusinessException providerError() {
        return new BusinessException(ErrorCode.KAKAO_PROVIDER_ERROR);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TokenResponse(@JsonProperty("access_token") String accessToken) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserIdResponse(Long id) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProviderErrorResponse(Integer code) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserResponse(Long id, @JsonProperty("kakao_account") KakaoAccount account) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KakaoAccount(
            String email,
            @JsonProperty("is_email_valid") Boolean emailValid,
            @JsonProperty("is_email_verified") Boolean emailVerified
    ) {
        String verifiedEmail() {
            if (Boolean.TRUE.equals(emailValid) && Boolean.TRUE.equals(emailVerified) && StringUtils.hasText(email)) {
                return email;
            }
            return null;
        }
    }
}
