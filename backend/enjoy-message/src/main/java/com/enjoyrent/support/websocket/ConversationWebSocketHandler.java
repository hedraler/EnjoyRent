package com.enjoyrent.support.websocket;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.identity.dto.CurrentUserResponse;
import com.enjoyrent.support.SupportContracts.Send;
import com.enjoyrent.support.SupportService;
import com.enjoyrent.support.ChatScope;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.support.websocket.ConversationFrames.Command;
import com.enjoyrent.support.websocket.ConversationFrames.Event;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;

/**
 * 一对一咨询的原生WebSocket处理器，负责首次鉴权、幂等发送确认及按参与人定向推送。
 * 复用HTTP认证组件和留言服务，在每次发送、推送与连接检查时校验登录有效性。
 * 本实例管理多标签页连接，慢连接或推送失败会关闭连接，由客户端重连并读取持久消息。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ConversationWebSocketHandler extends TextWebSocketHandler {
    private final Trust trust;
    private final InternalClient client;
    private final SupportService support;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final ThreadPoolTaskExecutor conversationPushExecutor;
    private final ThreadPoolTaskScheduler connectionScheduler = new ThreadPoolTaskScheduler();
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private ScheduledFuture<?> inspection;

    /** 启动连接检查，清理未鉴权、心跳失联、凭证过期或已撤销的连接。 */
    @PostConstruct
    public void startInspection() {
        connectionScheduler.setPoolSize(1);
        connectionScheduler.setThreadNamePrefix("conversation-heartbeat-");
        connectionScheduler.setRemoveOnCancelPolicy(true);
        connectionScheduler.initialize();
        inspection = connectionScheduler.scheduleWithFixedDelay(this::inspectConnections, Duration.ofSeconds(5));
    }

    /** 建立有界文本连接，拒绝URL中的凭证参数，等待客户端发送AUTH。 */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        if (session.getUri() == null || session.getUri().getRawQuery() != null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        session.setTextMessageSizeLimit(8192);
        synchronized (connections) {
            if (connections.size() >= 512) {
                session.close(CloseStatus.SERVICE_OVERLOAD);
                return;
            }
            connections.put(session.getId(), new Connection(session));
        }
    }

    /** 处理鉴权、发送留言和心跳，所有错误使用统一JSON并关联原请求UUID。 */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Connection connection = connections.get(session.getId());
        if (connection == null) return;
        if (connection.userId == 0 && connection.createdAt.plusSeconds(10).isBefore(Instant.now())) {
            close(connection, CloseStatus.POLICY_VIOLATION);
            return;
        }
        Command command = null;
        try {
            command = mapper.readValue(message.getPayload(), Command.class);
            if (command == null || command.type() == null) throw new IllegalArgumentException();
            connection.lastSeen = Instant.now();
            if ("AUTH".equals(command.type()) && connection.jwt == null) {
                authenticate(connection, command.accessToken(), command.workspace());
                return;
            }
            BusinessActor actor = actor(connection);
            switch (command.type()) {
                case "PING" -> write(connection, ApiResponse.success(new Event("PONG", null, null, null)));
                case "SEND_MESSAGE" -> send(connection, command, actor);
                default -> throw new IllegalArgumentException();
            }
        } catch (CredentialsExpiredException | JwtException exception) {
            error(connection, 40101, "访问凭证已过期或无效", command);
            close(connection, new CloseStatus(4001, "AUTH_REQUIRED"));
        } catch (AuthenticationException exception) {
            error(connection, 40103, "登录已失效，请重新登录", command);
            close(connection, new CloseStatus(4003, "LOGIN_REVOKED"));
        } catch (JacksonException | IllegalArgumentException exception) {
            error(connection, 40001, "消息格式或内容不合法", command);
            if (connection.jwt == null) close(connection, CloseStatus.POLICY_VIOLATION);
        } catch (ResponseStatusException exception) {
            error(connection, exception.getStatusCode().value() * 100 + 1, exception.getReason(), command);
            if (connection.userId == 0 || exception.getStatusCode().value() == 403)
                close(connection, new CloseStatus(4004, "WORKSPACE_DENIED"));
        } catch (DuplicateKeyException exception) {
            error(connection, 40901, "消息标识已被使用，请核对原消息", command);
        } catch (DataAccessException exception) {
            error(connection, 50301, "服务暂不可用，请稍后重试", command);
            close(connection, CloseStatus.SERVER_ERROR);
        } catch (RuntimeException exception) {
            log.warn("咨询消息处理失败，异常类型={}", exception.getClass().getSimpleName());
            error(connection, 50301, "消息暂未确认，请使用原请求标识重试", command);
            close(connection, CloseStatus.SERVER_ERROR);
        }
    }

    /** 验证访问凭证并绑定用户，同一用户最多保留八个连接。 */
    private void authenticate(Connection connection, String token,String workspace) {
        if (token == null || token.length() > 6000) throw new IllegalArgumentException();
        Trust.Identity jwt;
        try { jwt=trust.access(token); }
        catch(SecurityException invalid){throw new CredentialsExpiredException("登录已失效");}
        BusinessActor actor = actor(jwt);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        synchronized (connections) {
            long count = connections.values().stream().filter(item -> item.userId == actor.userId()).count();
            if (count >= 8) {
                close(connection, CloseStatus.SERVICE_OVERLOAD);
                return;
            }
            connection.jwt = jwt;
            connection.workspace = workspace;
            connection.scope = scope;
            connection.userId = actor.userId();
        }
        write(connection, ApiResponse.success(new Event("AUTHENTICATED", null, null, null)));
    }

    /** 从已验签JWT恢复当前业务身份，并重新检查到期、Redis撤销与账号状态。 */
    private BusinessActor actor(Connection connection) {
        BusinessActor actor = actor(connection.jwt);
        ChatScope.workspace(connection.workspace, actor);
        return actor;
    }

    private BusinessActor actor(Trust.Identity jwt) {
        if (jwt == null || jwt.expiry() == null || !jwt.expiry().isAfter(Instant.now())) {
            throw new CredentialsExpiredException("访问凭证已到期");
        }
        try {
            var user=client.call("user","/internal/session",true,CurrentUserResponse.class,jwt);
            if(user.id()!=jwt.id())throw new CredentialsExpiredException("登录已失效");
            return new BusinessActor(user.id(),user.roles().stream().map(role->"ROLE_"+role)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet()));
        } catch(ResponseStatusException failure) {
            if (failure.getStatusCode().value()==401)
                throw new org.springframework.security.authentication.BadCredentialsException("登录已撤销");
            throw failure;
        }
    }

    /** 校验指令后调用事务服务，只有持久化事务完成才向当前连接确认已发送。 */
    private void send(Connection connection, Command command, BusinessActor actor) {
        Send input = new Send(command.body(), command.requestId());
        if (command.conversationId() == null || command.conversationId() <= 0
                || !validator.validate(input).isEmpty()) {
            throw new IllegalArgumentException();
        }
        var saved = support.send(command.conversationId(), input, actor,connection.scope);
        write(connection, ApiResponse.success(new Event("MESSAGE_ACK", command.requestId(), command.conversationId(), saved)));
    }

    /** 仅在业务事务提交后安排定向推送，队列满时关闭相关连接以触发数据库补查。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterCommit(ConversationChanged change) {
        if (!distributedChat) enqueue(change);
    }

    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean distributedChat;

    public void enqueue(ConversationChanged change) {
        try {
            conversationPushExecutor.execute(() -> deliver(change));
        } catch (RejectedExecutionException exception) {
            connections.values().stream().filter(connection -> participant(connection, change))
                    .forEach(connection -> close(connection, CloseStatus.SERVER_ERROR));
        }
    }

    /** 向两位参与人的全部在线连接推送，失效登录不能接收私密消息。 */
    private void deliver(ConversationChanged change) {
        Event event = new Event(change.type(),
                change.requestId(), "INBOX_UPDATED".equals(change.type()) ? null : change.conversationId(), change.message());
        for (Connection connection : connections.values()) {
            if (participant(connection, change) && valid(connection)) {
                write(connection, ApiResponse.success(event));
            }
        }
    }

    /** Redis 重新订阅后，客户端从各自身份的历史补齐短暂断线期间的事件。 */
    public void resync() {
        for (Connection c : connections.values()) {
            if (c.userId>0) write(c,ApiResponse.success(new Event("SYNC_REQUIRED",null,null,null)));
        }
    }

    /** 判断已鉴权连接是否属于数据库确定的会话参与人。 */
    private boolean participant(Connection connection, ConversationChanged change) {
        return connection.userId > 0
                && !("INBOX_UPDATED".equals(change.type()) && "CREATOR".equals(connection.workspace))
                && ((connection.userId == change.firstUserId() && connection.scope == change.firstScope()) || (connection.userId == change.secondUserId() && connection.scope == change.secondScope()));
    }

    /** 重新验证连接身份，失败时关闭连接并要求客户端刷新或重新登录。 */
    private boolean valid(Connection connection) {
        try {
            actor(connection);
            return true;
        } catch (CredentialsExpiredException exception) {
            close(connection, new CloseStatus(4001, "AUTH_REQUIRED"));
        } catch (AuthenticationException exception) {
            close(connection, new CloseStatus(4003, "LOGIN_REVOKED"));
        } catch (ResponseStatusException exception) {
            close(connection, new CloseStatus(4004, "WORKSPACE_DENIED"));
        } catch (RuntimeException exception) {
            close(connection, CloseStatus.SERVER_ERROR);
        }
        return false;
    }

    /** 检查鉴权期限与心跳，周期身份检查在线程池执行。 */
    public void inspectConnections() {
        Instant now = Instant.now();
        for (Connection connection : connections.values()) {
            if ((connection.userId == 0 && connection.createdAt.plusSeconds(10).isBefore(now))
                    || connection.lastSeen.plusSeconds(60).isBefore(now)) {
                close(connection, CloseStatus.POLICY_VIOLATION);
            } else if (connection.userId > 0 && connection.lastCheck.plusSeconds(20).isBefore(now)) {
                connection.lastCheck = now;
                try {
                    conversationPushExecutor.execute(() -> valid(connection));
                } catch (RejectedExecutionException exception) {
                    close(connection, CloseStatus.SERVER_ERROR);
                }
            }
        }
    }

    /** 将固定错误说明和原请求标识写成统一响应，避免回显凭证或非法输入。 */
    private void error(Connection connection, int code, String message, Command command) {
        UUID requestId = command == null ? null : command.requestId();
        Long conversationId = command == null ? null : command.conversationId();
        write(connection, new ApiResponse<>(code, message, new Event("ERROR", requestId, conversationId, null)));
    }

    /** 串行写入有界发送缓冲，写入失败时移除连接以便客户端重连。 */
    private void write(Connection connection, ApiResponse<Event> response) {
        try {
            if (connection.session.isOpen()) {
                connection.session.sendMessage(new TextMessage(mapper.writeValueAsString(response)));
            }
        } catch (IOException | RuntimeException exception) {
            close(connection, CloseStatus.SERVER_ERROR);
        }
    }

    /** 移除连接并释放容器资源，重复关闭允许安全调用。 */
    private void close(Connection connection, CloseStatus status) {
        connections.remove(connection.session.getId(), connection);
        try {
            connection.session.close(status);
        } catch (IOException ignored) {
            // 连接可能已由网络或容器关闭。
        }
    }

    /** 连接断开后移除当前实例保存的身份和会话对象。 */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        connections.remove(session.getId());
    }

    /** 传输异常后关闭连接，持久消息由重连后的查询恢复。 */
    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        Connection connection = connections.get(session.getId());
        if (connection != null) close(connection, CloseStatus.SERVER_ERROR);
    }

    /** 应用停止时取消连接检查并关闭所有在线连接。 */
    @PreDestroy
    public void shutdown() {
        if (inspection != null) inspection.cancel(false);
        connectionScheduler.shutdown();
        connections.values().forEach(connection -> close(connection, CloseStatus.GOING_AWAY));
    }

    /** 单条连接的内存状态，保存验证后的JWT、活动时刻与有界串行发送器。 */
    private static final class Connection {
        private final WebSocketSession session;
        private final Instant createdAt = Instant.now();
        private volatile Instant lastSeen = createdAt;
        private volatile Instant lastCheck = createdAt;
        private volatile Trust.Identity jwt;
        private volatile long userId;
        private volatile String workspace;
        private volatile ChatScope scope;

        /** 包装容器连接，限制发送阻塞时间与缓冲字节数。 */
        private Connection(WebSocketSession session) {
            this.session = new ConcurrentWebSocketSessionDecorator(session, 10000, 262144);
        }
    }
}
