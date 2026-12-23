package com.thphatts.clinicportal.config.security;

import com.thphatts.clinicportal.modules.chat.service.ChatService;
import com.thphatts.clinicportal.modules.user.entity.User;
import com.thphatts.clinicportal.modules.user.entity.enums.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebSocketAuthInterceptorTest {

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private CustomUserDetailsService userDetailsService;

    @Mock
    private ObjectProvider<ChatService> chatServiceProvider;

    @Mock
    private ChatService chatService;

    @Mock
    private MessageChannel channel;

    @InjectMocks
    private WebSocketAuthInterceptor interceptor;

    private UserPrincipal currentUser;

    @BeforeEach
    void setUp() {
        currentUser = new UserPrincipal(User.builder()
                .id("patient-1")
                .username("patient")
                .password("encoded-password")
                .role(Role.ROLE_PATIENT)
                .build());
        when(chatServiceProvider.getObject()).thenReturn(chatService);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"CONNECT", "STOMP"})
    void connectCommandsWithoutTokenAreRejected(StompCommand command) {
        Message<byte[]> message = frame(command, null, null, null);

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
    }

    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"CONNECT", "STOMP"})
    void connectCommandsWithInvalidTokenAreRejected(StompCommand command) {
        when(jwtTokenProvider.validateToken("invalid-token")).thenReturn(false);
        Message<byte[]> message = frame(command, null, null, "Bearer invalid-token");

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
    }

    @Test
    void unauthenticatedSubscribeIsRejected() {
        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, "/topic/chat.1", null, null);

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
        verify(chatService, never()).checkRoomAccess(anyLong(), any());
    }

    @Test
    void unauthenticatedSendIsRejected() {
        Message<byte[]> message = frame(StompCommand.SEND, "/app/chat.send", null, null);

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "/topic/**",
            "/topic/*",
            "/topic/chat.*",
            "/topic/chat.1.x",
            "/queue/x",
            "/user/queue/x"
    })
    void invalidSubscribeDestinationsAreRejectedWithoutRoomAccessCheck(String destination) {
        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, destination, currentUser, null);

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
        verify(chatService, never()).checkRoomAccess(anyLong(), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"/topic/chat.1", "/queue/x"})
    void invalidSendDestinationsAreRejected(String destination) {
        Message<byte[]> message = frame(StompCommand.SEND, destination, currentUser, null);

        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message, channel));
    }

    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"CONNECT", "STOMP"})
    void validConnectCommandsAttachUserPrincipal(StompCommand command) {
        when(jwtTokenProvider.validateToken("valid-token")).thenReturn(true);
        when(jwtTokenProvider.getUsernameFromToken("valid-token")).thenReturn("patient");
        when(userDetailsService.loadUserByUsername("patient")).thenReturn(currentUser);
        Message<byte[]> message = frame(command, null, null, "Bearer valid-token");

        Message<?> result = interceptor.preSend(message, channel);

        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(result, StompHeaderAccessor.class);
        assertNotNull(accessor);
        UsernamePasswordAuthenticationToken authentication = assertInstanceOf(
                UsernamePasswordAuthenticationToken.class,
                accessor.getUser());
        assertSame(currentUser, authentication.getPrincipal());
    }

    @Test
    void exactChatTopicForRoomMemberIsAllowed() {
        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, "/topic/chat.1", currentUser, null);

        Message<?> result = interceptor.preSend(message, channel);

        assertSame(message, result);
        verify(chatService).checkRoomAccess(1L, currentUser);
    }

    @Test
    void authenticatedSendToApplicationDestinationIsAllowed() {
        Message<byte[]> message = frame(StompCommand.SEND, "/app/chat.send", currentUser, null);

        Message<?> result = interceptor.preSend(message, channel);

        assertSame(message, result);
    }

    @Test
    void heartbeatIsAllowed() {
        Message<byte[]> heartbeat = MessageBuilder.createMessage(
                new byte[0],
                StompHeaderAccessor.createForHeartbeat().getMessageHeaders());

        Message<?> result = interceptor.preSend(heartbeat, channel);

        assertSame(heartbeat, result);
    }

    @ParameterizedTest
    @EnumSource(value = StompCommand.class, names = {"DISCONNECT", "UNSUBSCRIBE"})
    void sessionLifecycleCommandsAreAllowed(StompCommand command) {
        Message<byte[]> message = frame(command, null, null, null);

        Message<?> result = interceptor.preSend(message, channel);

        assertSame(message, result);
    }

    private Message<byte[]> frame(
            StompCommand command,
            String destination,
            UserPrincipal user,
            String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setLeaveMutable(true);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (user != null) {
            accessor.setUser(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
        }
        if (authorization != null) {
            accessor.setNativeHeader("Authorization", authorization);
        }
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
