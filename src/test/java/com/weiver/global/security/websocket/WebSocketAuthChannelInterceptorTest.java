package com.weiver.global.security.websocket;

import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.jwt.BearerTokenResolver;
import com.weiver.global.security.jwt.JwtProperties;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.jwt.repository.BlacklistTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WebSocketAuthChannelInterceptorTest {

    private static final String SECRET = "test-secret-key-for-jwt-token-provider-unit-test-1234567890";
    private static final long ACCESS_TOKEN_EXPIRATION = 1000L * 60 * 10;            // 10분
    private static final long REFRESH_TOKEN_EXPIRATION = 1000L * 60 * 60 * 24 * 14; // 14일
    private static final String PUBLIC_ID = "uuid-applicant-171";
    private static final UserRole ROLE = UserRole.APPLICANT;
    private static final long TOKEN_VERSION = 0L;

    private final JwtTokenProvider jwtTokenProvider = new JwtTokenProvider(
            new JwtProperties(SECRET, ACCESS_TOKEN_EXPIRATION, REFRESH_TOKEN_EXPIRATION));
    private final BearerTokenResolver bearerTokenResolver = new BearerTokenResolver();
    private final BlacklistTokenRepository blacklistTokenRepository = mock(BlacklistTokenRepository.class);
    private final TokenVersionRepository tokenVersionRepository = mock(TokenVersionRepository.class);
    private final MessageChannel channel = mock(MessageChannel.class);
    private final WebSocketAuthChannelInterceptor interceptor = new WebSocketAuthChannelInterceptor(
            jwtTokenProvider, blacklistTokenRepository, tokenVersionRepository, bearerTokenResolver);

    @Test
    @DisplayName("대조군: CONNECT의 Authorization Bearer에 Access Token을 넣으면 사용자가 설정된다")
    void connect_WithAccessTokenInAuthorization_SetsUser() {
        // given
        String accessToken = jwtTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + accessToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(accessToken);

        // when
        interceptor.preSend(message, channel);

        // then
        assertThat(accessor.getUser()).isNotNull();
        assertThat(accessor.getUser().getName()).isNotBlank();
    }

    @Test
    @DisplayName("CONNECT의 Authorization Bearer에 Refresh Token을 넣으면 AccessDeniedException이 발생한다")
    void connect_WithRefreshTokenInAuthorization_Denied() {
        // given
        String refreshToken = jwtTokenProvider.createRefreshToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + refreshToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(refreshToken);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("CONNECT의 access_token 헤더에 Refresh Token을 넣으면 AccessDeniedException이 발생한다")
    void connect_WithRefreshTokenInAccessTokenHeader_Denied() {
        // given
        String refreshToken = jwtTokenProvider.createRefreshToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("access_token", refreshToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(refreshToken);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("CONNECT에 token_type 클레임이 없는 기존 토큰을 넣으면 AccessDeniedException이 발생한다")
    void connect_WithLegacyTokenWithoutTokenType_Denied() {
        // given
        String legacyToken = buildLegacyToken();
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + legacyToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(legacyToken);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(accessor.getUser()).isNull();
    }

    @Test
    @DisplayName("CONNECT에 만료된 Access Token을 넣으면 기존처럼 TOKEN_EXPIRED BusinessException이 전파된다")
    void connect_WithExpiredAccessToken_ThrowsTokenExpired() {
        // given
        JwtTokenProvider expiredAccessTokenProvider = new JwtTokenProvider(
                new JwtProperties(SECRET, -60_000L, REFRESH_TOKEN_EXPIRATION));
        String expiredAccessToken = expiredAccessTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + expiredAccessToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        when(blacklistTokenRepository.exists(expiredAccessToken)).thenReturn(false);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.TOKEN_EXPIRED);
        assertThat(accessor.getUser()).isNull();
    }

    @Test
    @DisplayName("탈퇴·비밀번호 변경으로 토큰 버전이 올라간 뒤 그 전 Access Token으로 CONNECT하면 AccessDeniedException이 발생한다(#249)")
    void connect_WithAccessTokenIssuedBeforeVersionIncrease_Denied() {
        // given: 버전 0으로 발급한 토큰, 현재 버전은 1
        String accessToken = jwtTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + accessToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        when(blacklistTokenRepository.exists(accessToken)).thenReturn(false);
        when(tokenVersionRepository.getCurrentVersion(PUBLIC_ID, ROLE)).thenReturn(TOKEN_VERSION + 1);

        // when & then: CONNECT 단계에서 거부된다
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Invalid WebSocket access token version");
        assertThat(accessor.getUser()).isNull();
    }

    @DisplayName("기발급 기업 principal을 가진 기존 STOMP 연결은 SEND·MESSAGE·SUBSCRIBE에서 차단한다")
    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"SEND", "MESSAGE", "SUBSCRIBE"})
    void rejectsExistingCompanyPrincipal(StompCommand command) {
        var accessor = StompHeaderAccessor.create(command);
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                new AuthenticatedPrincipal(PUBLIC_ID, UserRole.COMPANY), null));
        var message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("CONNECT에 성공하면 검증한 토큰 버전을 세션 속성에 남긴다(#254)")
    void connect_Success_StoresTokenVersionInSession() {
        // given
        String accessToken = jwtTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + accessToken);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(accessToken);

        // when
        interceptor.preSend(message, channel);

        // then
        assertThat(accessor.getSessionAttributes()).containsEntry("connectedTokenVersion", TOKEN_VERSION);
    }

    @Test
    @DisplayName("CONNECT에 세션 속성이 없으면 AccessDeniedException이 발생하고 사용자를 설정하지 않는다(#254)")
    void connect_WithoutSessionAttributes_Denied() {
        // given
        String accessToken = jwtTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + accessToken);
        accessor.setSessionAttributes(null);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        stubRepositories(accessToken);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("WebSocket session attributes are required");
        assertThat(accessor.getUser()).isNull();
    }

    @DisplayName("연결 뒤 토큰 버전이 그대로면 SEND·SUBSCRIBE를 통과시킨다(#254)")
    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"SEND", "SUBSCRIBE"})
    void connectedSession_WithSameTokenVersion_Passes(StompCommand command) {
        // given
        ConnectedSession session = connect();
        Message<byte[]> message = sessionMessage(command, session);
        when(tokenVersionRepository.getCurrentVersion(PUBLIC_ID, ROLE)).thenReturn(TOKEN_VERSION);

        // when
        Message<?> result = interceptor.preSend(message, channel);

        // then
        assertThat(result).isSameAs(message);
    }

    @DisplayName("연결 뒤 탈퇴·비밀번호 변경으로 토큰 버전이 오르면 SEND·MESSAGE·SUBSCRIBE를 거부한다(#254)")
    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"SEND", "MESSAGE", "SUBSCRIBE"})
    void connectedSession_AfterTokenVersionIncrease_Denied(StompCommand command) {
        // given: 버전 0으로 연결한 뒤 현재 버전이 1로 올랐다
        ConnectedSession session = connect();
        Message<byte[]> message = sessionMessage(command, session);
        when(tokenVersionRepository.getCurrentVersion(PUBLIC_ID, ROLE)).thenReturn(TOKEN_VERSION + 1);

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Invalid WebSocket access token version");
    }

    @DisplayName("세션 속성에 연결 때 토큰 버전이 없으면 SEND·MESSAGE·SUBSCRIBE를 거부한다(#254)")
    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"SEND", "MESSAGE", "SUBSCRIBE"})
    void sessionWithoutConnectedTokenVersion_Denied(StompCommand command) {
        // given
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setUser(new UsernamePasswordAuthenticationToken(new AuthenticatedPrincipal(PUBLIC_ID, ROLE), null));
        accessor.setSessionAttributes(new HashMap<>());
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("WebSocket session token version is missing");
        verifyNoInteractions(tokenVersionRepository);
    }

    @DisplayName("세션 속성 맵이 없거나 저장된 버전이 Long이 아니면 SEND를 거부한다(#254)")
    @ParameterizedTest
    @MethodSource("invalidSessionAttributes")
    void sessionWithInvalidConnectedTokenVersion_Denied(Map<String, Object> sessionAttributes) {
        // given
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setUser(new UsernamePasswordAuthenticationToken(new AuthenticatedPrincipal(PUBLIC_ID, ROLE), null));
        accessor.setSessionAttributes(sessionAttributes);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("WebSocket session token version is missing");
        verifyNoInteractions(tokenVersionRepository);
    }

    static Stream<Map<String, Object>> invalidSessionAttributes() {
        return Stream.of(
                null,
                Map.of("connectedTokenVersion", "0"),
                Map.of("connectedTokenVersion", 0)
        );
    }

    @DisplayName("CONNECT로 인증하지 않은 연결의 SEND·MESSAGE·SUBSCRIBE는 거부한다(#254)")
    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"SEND", "MESSAGE", "SUBSCRIBE"})
    void unauthenticatedSession_Denied(StompCommand command) {
        // given: CONNECT를 거치지 않아 사용자가 없다
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionAttributes(new HashMap<>());
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        // when & then
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("WebSocket authentication is required");
        verifyNoInteractions(tokenVersionRepository);
    }

    /** CONNECT를 실제로 통과시켜 사용자와 세션 속성을 얻는다. */
    private ConnectedSession connect() {
        String accessToken = jwtTokenProvider.createAccessToken(PUBLIC_ID, ROLE, TOKEN_VERSION);
        StompHeaderAccessor accessor = connectAccessor("Authorization", "Bearer " + accessToken);
        stubRepositories(accessToken);
        interceptor.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), channel);
        reset(tokenVersionRepository);
        return new ConnectedSession(accessor.getUser(), accessor.getSessionAttributes());
    }

    /** 같은 연결에서 이어 보낸 메시지. Spring은 연결의 사용자와 세션 속성을 메시지마다 채운다. */
    private Message<byte[]> sessionMessage(StompCommand command, ConnectedSession session) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setUser(session.user());
        accessor.setSessionAttributes(session.attributes());
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private record ConnectedSession(Principal user, Map<String, Object> attributes) {
    }

    private String buildLegacyToken() {
        SecretKey secretKey = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        Date now = new Date();
        return Jwts.builder()
                .subject(PUBLIC_ID)
                .claim("role", ROLE.name())
                .claim("tokenVersion", TOKEN_VERSION)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ACCESS_TOKEN_EXPIRATION))
                .signWith(secretKey)
                .compact();
    }

    private StompHeaderAccessor connectAccessor(String headerName, String headerValue) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader(headerName, headerValue);
        // 실제 연결에서는 Spring이 WebSocket 세션의 속성 맵을 넣어 준다.
        accessor.setSessionAttributes(new HashMap<>());
        accessor.setLeaveMutable(true);
        return accessor;
    }

    private void stubRepositories(String token) {
        when(blacklistTokenRepository.exists(token)).thenReturn(false);
        when(tokenVersionRepository.getCurrentVersion(PUBLIC_ID, ROLE)).thenReturn(TOKEN_VERSION);
    }
}
