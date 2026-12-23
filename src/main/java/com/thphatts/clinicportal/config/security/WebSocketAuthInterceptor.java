package com.thphatts.clinicportal.config.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import com.thphatts.clinicportal.modules.chat.service.ChatService;

/**
 * Kiểm tra từng frame STOMP từ client.
 * CONNECT/STOMP: bắt buộc header "Authorization: Bearer <token>" (không từ query param).
 * SUBSRIBE: Chỉ /topic/chat.{roomId} và phải là thành viên phòng
 * SEND: chỉ tới /app/** 
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {
    private static final Pattern CHAT_TOPIC = Pattern.compile("/topic/chat\\.(\\d{1,18})");
    private final JwtTokenProvider jwtTokenProvider;
    private final CustomUserDetailsService userDetailsService;

    // ObjectProvider: Chỉ lấy ChatService khi cần, tránh vòng phụ thuộc cấu hình Websocket của Spring
    private final ObjectProvider<ChatService> chatService;
   @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message; // heartbeat
        }
        switch (accessor.getCommand()) {
            case CONNECT, STOMP -> accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization")));
            case SUBSCRIBE -> {
                UserPrincipal user = requireUser(accessor);
                Matcher room = CHAT_TOPIC.matcher(String.valueOf(accessor.getDestination()));
                if (!room.matches()) {
                    throw new AccessDeniedException("Không được subscribe destination này");
                }
                chatService.getObject().checkRoomAccess(Long.valueOf(room.group(1)), user);
            }
            case SEND -> {
                requireUser(accessor);
                String destination = accessor.getDestination();
                if (destination == null || !destination.startsWith("/app/")) {
                    throw new AccessDeniedException("Chỉ được gửi tới /app/**");
                }
            }
            default -> { } // DISCONNECT, UNSUBSCRIBE, ...: cho qua
        }
        return message;
    }

    private UsernamePasswordAuthenticationToken authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            throw new AccessDeniedException("Thiếu access token");
        }
        String token = header.substring(7);
        if (!jwtTokenProvider.validateToken(token)) {
            throw new AccessDeniedException("Access token không hợp lệ hoặc đã hết hạn");
        }
        UserDetails user = userDetailsService.loadUserByUsername(jwtTokenProvider.getUsernameFromToken(token));
        return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
    }

    private UserPrincipal requireUser(StompHeaderAccessor accessor) {
        if (accessor.getUser() instanceof UsernamePasswordAuthenticationToken auth
                && auth.getPrincipal() instanceof UserPrincipal user) {
            return user;
        }
        throw new AccessDeniedException("Chưa xác thực");
    }
}
