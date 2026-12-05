package com.weiver.auth.service;

import com.weiver.auth.dto.KakaoProfile;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestToUriTemplate;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KakaoOAuthClientTest {

    private static final URI CALLBACK = URI.create("https://api.weiverai.com/api/auth/applicants/kakao/callback");
    private static final URI FRONTEND_RETURN = URI.create("https://weiverai.com/auth/kakao/return");
    private static final String UNLINK = "https://kapi.kakao.com/v1/user/unlink";
    private static final long KAKAO_USER_ID = 123456789L;

    private MockRestServiceServer server;
    private KakaoOAuthClient client;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new KakaoOAuthClient(new KakaoOAuthProperties("mock-client", "mock-secret", CALLBACK, FRONTEND_RETURN, null,
                "1234", "mock-admin-key", "mock-primary-key"),
                builder.build());
    }

    @Test
    void reauthAsksKakaoToPromptForLogin() {
        URI loginUri = client.authorizationUri("mock-state", false);
        URI reauthUri = client.authorizationUri("mock-state", true);

        assertThat(loginUri.getHost()).isEqualTo("kauth.kakao.com");
        assertThat(loginUri.getQuery()).contains("state=mock-state").doesNotContain("prompt=", "mock-secret");
        assertThat(reauthUri.getQuery()).contains("prompt=login");
    }

    @Test
    void fetchUserExchangesCodeAndOnlyReturnsVerifiedEmail() {
        mockTokenExchange();
        mockProfile("""
                {"id":123456789,"connected_at":"unused","kakao_account":{
                  "email":"verified@example.com","is_email_valid":true,"is_email_verified":true}}
                """);

        assertThat(client.fetchUser("mock-code")).isEqualTo(new KakaoProfile(123456789L, "verified@example.com"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"id\":123456789}",
            "{\"id\":123456789,\"kakao_account\":{\"email\":\"mock@example.com\",\"is_email_valid\":true,\"is_email_verified\":false}}",
            "{\"id\":123456789,\"kakao_account\":{\"email\":\"mock@example.com\",\"is_email_valid\":false,\"is_email_verified\":true}}",
            "{\"id\":123456789,\"kakao_account\":{\"email\":\"mock@example.com\",\"is_email_valid\":true}}"
    })
    void missingOrUnverifiedEmailIsOmitted(String response) {
        mockTokenExchange();
        mockProfile(response);

        assertThat(client.fetchUser("mock-code")).isEqualTo(new KakaoProfile(123456789L, null));
        server.verify();
    }

    @Test
    void providerErrorBodyAndCredentialsAreNotPropagated() {
        server.expect(requestTo("https://kauth.kakao.com/oauth/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body("{\"error_description\":\"mock-code mock-secret\"}"));

        assertThatThrownBy(() -> client.fetchUser("mock-code"))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(ErrorCode.KAKAO_PROVIDER_ERROR);
                    assertThat(error.getMessage()).doesNotContain("mock-code", "mock-secret");
                    assertThat(error.getCause()).isNull();
                });
        server.verify();
    }

    @Test
    void unlinkUsesAppAdminKeyAndExactTarget() {
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("target_id_type", "user_id");
        form.add("target_id", "123456789");
        server.expect(requestTo(UNLINK))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "KakaoAK mock-admin-key"))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, "application/x-www-form-urlencoded;charset=UTF-8"))
                .andExpect(content().formData(form))
                .andRespond(withSuccess("{\"id\":123456789}", MediaType.APPLICATION_JSON));

        client.unlink(KAKAO_USER_ID);
        server.verify();
    }

    @Test
    void alreadyDisconnectedUserCanFinishUnlinkAfterPartialFailure() {
        server.expect(requestTo(UNLINK))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body("{\"code\":-101,\"msg\":\"NotRegisteredUserException\"}"));

        client.unlink(KAKAO_USER_ID);
        server.verify();
    }

    @Test
    void delayedWebhookCanDistinguishTheCurrentConnection() {
        server.expect(queryParam("target_id_type", "user_id"))
                .andExpect(queryParam("target_id", "123456789"))
                .andExpect(requestToUriTemplate("https://kapi.kakao.com/v2/user/me?target_id_type=user_id&target_id=123456789&property_keys={keys}",
                        "[\"has_signed_up\"]"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "KakaoAK mock-admin-key"))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, "application/x-www-form-urlencoded;charset=UTF-8"))
                .andRespond(withSuccess("{\"id\":123456789}", MediaType.APPLICATION_JSON));

        assertThat(client.isConnected(KAKAO_USER_ID)).isTrue();
        server.verify();
    }

    @Test
    void documentedUnregisteredResponseMeansNoCurrentConnection() {
        server.expect(queryParam("target_id", "123456789"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body("{\"code\":-101}"));

        assertThat(client.isConnected(KAKAO_USER_ID)).isFalse();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"code\":-103}", "{\"id\":987654321}", "{\"msg\":\"mock-primary-key\"}", "malformed"})
    void unknownProviderResponseCannotAuthorizeLocalUnlink(String response) {
        server.expect(queryParam("target_id", "123456789"))
                .andRespond(withStatus(response.startsWith("{\"id\"") ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body(response));

        assertThatThrownBy(() -> client.isConnected(KAKAO_USER_ID))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(ErrorCode.KAKAO_PROVIDER_ERROR);
                    assertThat(error.getMessage()).doesNotContain(response);
                    assertThat(error.getCause()).isNull();
                });
        server.verify();
    }

    private void mockTokenExchange() {
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", "mock-client");
        form.add("client_secret", "mock-secret");
        form.add("redirect_uri", CALLBACK.toString());
        form.add("code", "mock-code");

        server.expect(requestTo("https://kauth.kakao.com/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formData(form))
                .andRespond(withSuccess("{\"access_token\":\"mock-provider-token\",\"refresh_token\":\"ignored\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void mockProfile(String response) {
        server.expect(requestToUriTemplate("https://kapi.kakao.com/v2/user/me?property_keys={keys}",
                        "[\"kakao_account.email\"]"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(queryParam("property_keys", "%5B%22kakao_account.email%22%5D"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer mock-provider-token"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }
}
