package com.enjoyrent.support.websocket;

import com.enjoyrent.identity.config.JwtUserConverter;
import com.enjoyrent.identity.config.SecurityConfig;
import com.enjoyrent.common.api.SecurityResponseWriter;
import com.enjoyrent.support.SupportController;
import com.enjoyrent.support.SupportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;

import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 咨询WebSocket的Spring MVC配置测试，验证实际组件装配、端点注册和来源限制。
 * 使用模拟Servlet上下文和业务依赖，不创建真实HTTP服务器。
 */
@WebMvcTest(controllers = SupportController.class, properties = "app.conversations.allowed-origins=http://127.0.0.1:5173")
@Import({ConversationWebSocketConfig.class, ConversationWebSocketHandler.class, SecurityConfig.class, SecurityResponseWriter.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ConversationWebSocketConfigTest {
    @Autowired @Qualifier("webSocketHandlerMapping") SimpleUrlHandlerMapping mapping;
    @Autowired MockMvc mvc;
    @MockitoBean SupportService support;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter identities;

    /** 验证咨询端点由真正的WebSocket处理器注册，开发来源允许而外站来源被拒绝。 */
    @Test
    void endpointIsRegisteredWithExplicitOrigins() throws Exception {
        Object mapped = mapping.getHandlerMap().get("/ws/conversations");
        assertThat(mapped).isInstanceOf(WebSocketHttpRequestHandler.class);
        var handler = (WebSocketHttpRequestHandler) mapped;
        var origin = handler.getHandshakeInterceptors().stream().filter(OriginHandshakeInterceptor.class::isInstance)
                .map(OriginHandshakeInterceptor.class::cast).findFirst().orElseThrow();
        assertThat(allowed(origin, handler, "http://127.0.0.1:5173")).isTrue();
        assertThat(allowed(origin, handler, "https://untrusted.invalid")).isFalse();
    }

    /** 匿名HTTP握手可进入WebSocket处理器，非法Origin仍由握手拦截器拒绝。 */
    @Test
    void handshakeUsesOriginChecksBeforeMessageAuthentication() throws Exception {
        mvc.perform(get("/ws/conversations").header("Origin", "https://untrusted.invalid"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/ws/conversations").header("Origin", "http://127.0.0.1:5173"))
                .andExpect(status().isBadRequest());
    }

    /** 使用模拟握手请求验证浏览器Origin，不执行实际网络升级。 */
    private boolean allowed(OriginHandshakeInterceptor interceptor, WebSocketHttpRequestHandler handler, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/conversations");
        request.setScheme("http");
        request.setServerName("127.0.0.1");
        request.setServerPort(8088);
        request.addHeader("Origin", origin);
        return interceptor.beforeHandshake(new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(new MockHttpServletResponse()), handler.getWebSocketHandler(), new HashMap<>());
    }
}
