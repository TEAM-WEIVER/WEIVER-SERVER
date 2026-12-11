package com.weiver.global.security.websocket;

import com.weiver.global.common.UserRole;
import com.weiver.global.security.jwt.BearerTokenResolver;
import com.weiver.global.security.jwt.JwtTokenProvider;
import com.weiver.global.security.jwt.repository.BlacklistTokenRepository;
import com.weiver.global.security.jwt.repository.TokenVersionRepository;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class WebSocketAuthChannelInterceptor implements ChannelInterceptor {

    private static final String ACCESS_TOKEN_HEADER = "access_token";
    // CONNECT 때 검증한 토큰 버전. 메시지 전송·구독마다 현재 버전과 다시 비교한다.
    private static final String CONNECTED_TOKEN_VERSION_ATTRIBUTE = "connectedTokenVersion";

    private final JwtTokenProvider jwtTokenProvider;
    private final BlacklistTokenRepository blacklistTokenRepository;
    private final TokenVersionRepository tokenVersionRepository;
    private final BearerTokenResolver bearerTokenResolver;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }
        // STOMP 명령이 아니라 메시지 타입으로 나눈다. 클라이언트가 SEND 대신 MESSAGE 프레임을 보내도
        // 타입은 똑같이 MESSAGE라 @MessageMapping까지 가기 때문이다.
        SimpMessageType messageType = accessor.getMessageType();
        if (messageType == SimpMessageType.MESSAGE || messageType == SimpMessageType.SUBSCRIBE) {
            if (!(accessor.getUser() instanceof UsernamePasswordAuthenticationToken authentication
                    && authentication.getPrincipal() instanceof AuthenticatedPrincipal principal)) {
                throw new AccessDeniedException("WebSocket authentication is required");
            }
            if (principal.role() != UserRole.APPLICANT) {
                throw new AccessDeniedException("WebSocket applicant role is required");
            }
            validateConnectedTokenVersion(accessor, principal);
            return message;
        }
        if (accessor.getCommand() != StompCommand.CONNECT) {
            return message;
        }

        String accessToken = resolveAccessToken(accessor);
        if (accessToken == null) {
            throw new AccessDeniedException("WebSocket access token is required");
        }
        if (blacklistTokenRepository.exists(accessToken)) {
            throw new AccessDeniedException("Blacklisted WebSocket access token");
        }
        if (!jwtTokenProvider.isAccessToken(accessToken)) {
            throw new AccessDeniedException("Invalid WebSocket access token type");
        }

        String publicId = jwtTokenProvider.getPublicId(accessToken);
        UserRole userRole = jwtTokenProvider.getRole(accessToken);
        if (userRole != UserRole.APPLICANT) {
            throw new AccessDeniedException("WebSocket applicant role is required");
        }
        long tokenVersion = jwtTokenProvider.getTokenVersion(accessToken);
        long currentTokenVersion = tokenVersionRepository.getCurrentVersion(publicId, userRole);

        if (tokenVersion != currentTokenVersion) {
            throw new AccessDeniedException("Invalid WebSocket access token version");
        }

        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes == null) {
            throw new AccessDeniedException("WebSocket session attributes are required");
        }
        sessionAttributes.put(CONNECTED_TOKEN_VERSION_ATTRIBUTE, tokenVersion);

        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(publicId, userRole);
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                principal,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + userRole.name()))
        );

        accessor.setUser(authentication);
        return message;
    }

    /**
     * 연결한 뒤 탈퇴·비밀번호 변경 등으로 토큰 버전이 오르면 메시지 전송(SEND·MESSAGE)과 SUBSCRIBE를 거부한다(#254).
     * HTTP의 {@code JwtAuthenticationFilter}가 요청마다 버전을 비교하는 것과 같은 규칙이다.
     * 여기서 예외가 나면 Spring이 클라이언트에 ERROR 프레임을 보내고 연결을 닫는다.
     */
    private void validateConnectedTokenVersion(StompHeaderAccessor accessor, AuthenticatedPrincipal principal) {
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        Object connectedTokenVersion = sessionAttributes == null
                ? null
                : sessionAttributes.get(CONNECTED_TOKEN_VERSION_ATTRIBUTE);
        if (!(connectedTokenVersion instanceof Long version)) {
            throw new AccessDeniedException("WebSocket session token version is missing");
        }
        if (version != tokenVersionRepository.getCurrentVersion(principal.publicId(), principal.role())) {
            throw new AccessDeniedException("Invalid WebSocket access token version");
        }
    }

    private String resolveAccessToken(StompHeaderAccessor accessor) {
        String authorizationHeader = firstNativeHeader(accessor, HttpHeaders.AUTHORIZATION);
        String accessToken = bearerTokenResolver.resolve(authorizationHeader);
        if (accessToken != null) {
            return accessToken;
        }

        return firstNativeHeader(accessor, ACCESS_TOKEN_HEADER);
    }

    private String firstNativeHeader(StompHeaderAccessor accessor, String headerName) {
        List<String> values = accessor.getNativeHeader(headerName);
        if (values == null || values.isEmpty()) {
            return null;
        }

        String value = values.get(0);
        return value != null && !value.isBlank() ? value : null;
    }
}
