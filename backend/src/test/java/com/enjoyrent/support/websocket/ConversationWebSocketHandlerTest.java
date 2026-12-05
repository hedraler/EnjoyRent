package com.enjoyrent.support.websocket;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.identity.config.JwtUserConverter;
import com.enjoyrent.support.SupportContracts.Message;
import com.enjoyrent.support.SupportContracts.Send;
import com.enjoyrent.support.SupportService;
import com.enjoyrent.support.event.ConversationChanged;
import static com.enjoyrent.support.ChatScope.PERSONAL;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 咨询WebSocket处理器的协议与权限测试，验证首次鉴权、发送确认、定向推送及失效连接清理。
 * 使用容器连接和业务服务替身，运行期间不监听HTTP端口或连接数据库。
 */
class ConversationWebSocketHandlerTest {
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final JwtUserConverter identities = mock(JwtUserConverter.class);
    private final SupportService support = mock(SupportService.class);
    private final ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
    private final Set<Long> revoked = new HashSet<>();
    private ValidatorFactory validators;
    private ConversationWebSocketHandler handler;

    /** 创建独立校验器和同步推送执行器，按测试凭证绑定真实用户ID。 */
    @BeforeEach
    void setup() {
        validators = Validation.buildDefaultValidatorFactory();
        handler = new ConversationWebSocketHandler(decoder, identities, support, json, validators.getValidator(),
                executor);
        when(decoder.decode(anyString())).thenAnswer(call -> token(Long.parseLong(call.getArgument(0)), 300));
        when(identities.convert(any())).thenAnswer(call -> {
            Jwt jwt = call.getArgument(0);
            if (revoked.contains(Long.parseLong(jwt.getSubject()))) throw new InvalidBearerTokenException("revoked");
            return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_TENANT")));
        });
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any(Runnable.class));
    }

    /** 释放连接和校验资源，测试不残留后台任务。 */
    @AfterEach
    void cleanup() {
        handler.shutdown();
        validators.close();
    }

    /** 未鉴权连接不能发送留言，错误使用ApiResponse格式且不调用业务服务。 */
    @Test
    void unauthenticatedMessagesAreRejected() throws Exception {
        Client client = client("anonymous");
        handler.handleTextMessage(client.session(), command(UUID.randomUUID()));
        assertThat(client.frames().getLast().path("code").asInt()).isEqualTo(40101);
        verify(support, never()).send(anyLong(), any(), any(), any());
        verify(client.session()).close(argThat(status -> status.getCode() == 4001));
    }

    /** 发送指令只使用连接已验证身份，确认包含数据库保存的消息及原UUID。 */
    @Test
    void sendAcknowledgesPersistedMessageWithAuthenticatedIdentity() throws Exception {
        Client client = authenticated("tenant", 42);
        UUID id = UUID.randomUUID();
        Message message = new Message(10, 42, "周末可以看房吗？", Instant.now());
        when(support.send(eq(7L), any(), any(), eq(com.enjoyrent.support.ChatScope.PERSONAL))).thenReturn(message);

        handler.handleTextMessage(client.session(), command(id));

        verify(support).send(eq(7L), eq(new Send("周末可以看房吗？", id)),
                eq(new BusinessActor(42, Set.of("ROLE_TENANT"))), eq(com.enjoyrent.support.ChatScope.PERSONAL));
        JsonNode ack = client.frames().getLast();
        assertThat(ack.path("code").asInt()).isZero();
        assertThat(ack.path("data").path("type").asText()).isEqualTo("MESSAGE_ACK");
        assertThat(ack.path("data").path("requestId").asText()).isEqualTo(id.toString());
        assertThat(ack.path("data").path("message").path("id").asLong()).isEqualTo(10);
    }

    /** 新消息仅推送给参与双方及其多标签页，其他登录用户无法接收。 */
    @Test
    void committedMessagesAreDeliveredOnlyToParticipants() throws Exception {
        Client tenant = authenticated("tenant", 42);
        Client owner = authenticated("owner", 77);
        Client ownerTab = authenticated("owner-tab", 77);
        Client outsider = authenticated("outsider", 99);
        var message = new Message(11, 42, "私密咨询", Instant.now());

        handler.afterCommit(new ConversationChanged(7, 42, PERSONAL, 77, PERSONAL, UUID.randomUUID(), message,"NEW_MESSAGE"));

        for (Client client : List.of(tenant, owner, ownerTab)) {
            assertThat(client.frames().getLast().path("data").path("message").path("body").asText()).isEqualTo("私密咨询");
        }
        assertThat(outsider.frames()).hasSize(1);
    }

    /** 登录撤销后既不能发新留言，也不能接收后续私密消息。 */
    @Test
    void revokedConnectionsAreClosedBeforeDelivery() throws Exception {
        Client owner = authenticated("owner", 77);
        revoked.add(77L);
        handler.afterCommit(new ConversationChanged(7, 42, PERSONAL, 77, PERSONAL, UUID.randomUUID(),
                new Message(12, 42, "不应泄露", Instant.now()),"NEW_MESSAGE"));
        assertThat(owner.frames()).hasSize(1);
        verify(owner.session()).close(argThat(status -> status.getCode() == 4003));
    }

    /** 保存失败时返回关联UUID的业务错误，不发送成功确认。 */
    @Test
    void unauthorizedConversationProducesCorrelatedError() throws Exception {
        Client client = authenticated("tenant", 42);
        UUID id = UUID.randomUUID();
        when(support.send(anyLong(), any(), any(), any())).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不可访问"));
        handler.handleTextMessage(client.session(), command(id));
        JsonNode error = client.frames().getLast();
        assertThat(error.path("code").asInt()).isEqualTo(40401);
        assertThat(error.path("data").path("type").asText()).isEqualTo("ERROR");
        assertThat(error.path("data").path("requestId").asText()).isEqualTo(id.toString());
    }

    /** 非法JSON、超长文字及缺失UUID不能进入持久化服务。 */
    @Test
    void invalidCommandsNeverReachServices() throws Exception {
        Client client = authenticated("tenant", 42);
        for (String frame : List.of("{", "null", "{\"type\":\"SEND_MESSAGE\",\"conversationId\":7,\"body\":\"你好\"}",
                json.writeValueAsString(new ConversationFrames.Command("SEND_MESSAGE", null, 7L, UUID.randomUUID(), "字".repeat(1001))))) {
            handler.handleTextMessage(client.session(), new TextMessage(frame));
            assertThat(client.frames().getLast().path("code").asInt()).isEqualTo(40001);
        }
        verifyNoInteractions(support);
    }

    /** 到期访问凭证不能建立已认证连接，Token不出现在错误响应中。 */
    @Test
    void expiredTokenRequiresRefresh() throws Exception {
        Client client = client("expired");
        doReturn(token(42, -1)).when(decoder).decode("expired-secret");
        handler.handleTextMessage(client.session(), new TextMessage("{\"type\":\"AUTH\",\"accessToken\":\"expired-secret\"}"));
        assertThat(client.frames().getLast().path("code").asInt()).isEqualTo(40101);
        assertThat(client.frames().toString()).doesNotContain("expired-secret");
        verify(client.session()).close(argThat(status -> status.getCode() == 4001));
    }

    /** 无效签名凭证被拒绝，关闭连接后不再接收会话事件。 */
    @Test
    void invalidTokenAndClosedConnectionsCannotReceiveMessages() throws Exception {
        Client client = client("invalid");
        doThrow(new BadJwtException("bad signature")).when(decoder).decode("broken");
        handler.handleTextMessage(client.session(), new TextMessage("{\"type\":\"AUTH\",\"accessToken\":\"broken\"}"));
        assertThat(client.frames().getLast().path("code").asInt()).isEqualTo(40101);
        Client owner = authenticated("owner", 77);
        handler.afterConnectionClosed(owner.session(), CloseStatus.NORMAL);
        handler.afterCommit(new ConversationChanged(7, 42, PERSONAL, 77, PERSONAL, null, null,"CONVERSATION_CREATED"));
        assertThat(owner.frames()).hasSize(1);
    }

    /** 建立并鉴权一个测试连接。 */
    private Client authenticated(String name, long userId) throws Exception {
        Client client = client(name);
        handler.handleTextMessage(client.session(), new TextMessage("{\"type\":\"AUTH\",\"accessToken\":\"" + userId + "\"}"));
        assertThat(client.frames().getLast().path("data").path("type").asText()).isEqualTo("AUTHENTICATED");
        return client;
    }

    /** 创建可记录输出和关闭行为的容器连接替身。 */
    private Client client(String name) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        List<JsonNode> frames = new ArrayList<>();
        AtomicBoolean open = new AtomicBoolean(true);
        when(session.getId()).thenReturn(name);
        when(session.getUri()).thenReturn(URI.create("ws://localhost/ws/conversations"));
        when(session.isOpen()).thenAnswer(call -> open.get());
        doAnswer(call -> { frames.add(json.readTree(((TextMessage) call.getArgument(0)).getPayload())); return null; })
                .when(session).sendMessage(any());
        doAnswer(call -> { open.set(false); return null; }).when(session).close(any());
        handler.afterConnectionEstablished(session);
        return new Client(session, frames);
    }

    /** 构造待发送的合法咨询指令。 */
    private TextMessage command(UUID id) {
        return new TextMessage(json.writeValueAsString(new ConversationFrames.Command("SEND_MESSAGE", null, 7L, id, "周末可以看房吗？")));
    }

    /** 构造仅用于测试身份转换的JWT。 */
    private Jwt token(long userId, long seconds) {
        return Jwt.withTokenValue("token-" + userId).header("alg", "RS256").subject(Long.toString(userId))
                .issuedAt(Instant.now().minusSeconds(60)).expiresAt(Instant.now().plusSeconds(seconds)).claim("sid", "test").build();
    }

    /** 测试连接与已写出的JSON帧。 */
    private record Client(WebSocketSession session, List<JsonNode> frames) {
    }
}
