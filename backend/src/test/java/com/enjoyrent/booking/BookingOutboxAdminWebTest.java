package com.enjoyrent.booking;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.enjoyrent.booking.controller.BookingOutboxAdminController;
import com.enjoyrent.infrastructure.messaging.BookingDelivery;
import com.enjoyrent.identity.config.JwtUserConverter;
import com.enjoyrent.identity.config.SecurityConfig;
import com.enjoyrent.common.api.SecurityResponseWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 运维定点恢复接口的 MVC 测试，核对管理员授权、入队语义、无效任务和队列拒绝的响应。 */
@WebMvcTest(controllers = BookingOutboxAdminController.class, properties = "app.booking.mq-enabled=true")
@Import({SecurityConfig.class, SecurityResponseWriter.class})
class BookingOutboxAdminWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean BookingDelivery delivery;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    private static final String PATH = "/api/admin/booking-outbox/{eventId}/retry";

    /** 匿名请求和普通账号不能触发后台投递。 */
    @Test
    void requiresAdmin() throws Exception {
        mvc.perform(post(PATH, "BOOKING_42")).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH, "BOOKING_42").with(role("OWNER"))).andExpect(status().isForbidden());
        verifyNoInteractions(delivery);
    }

    /** 受理只表示目标任务入队，已拒绝的入队请求返回可重试状态。 */
    @Test
    void acceptedOrRejectedQueue() throws Exception {
        when(delivery.replay("BOOKING_ACCEPTED_24")).thenReturn(true);
        mvc.perform(post(PATH, "BOOKING_ACCEPTED_24").with(role("ADMIN")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.code").value(0));
        mvc.perform(post(PATH, "BOOKING_42").with(role("ADMIN"))).andExpect(status().isServiceUnavailable());
        verify(delivery).replay("BOOKING_ACCEPTED_24");
        verify(delivery).replay("BOOKING_42");
    }

    /** 格式错误和原记录不存在分别保留参数错误与资源不存在语义。 */
    @Test
    void identifiesInvalidAndMissingKeys() throws Exception {
        when(delivery.replay("wrong")).thenThrow(new IllegalArgumentException());
        when(delivery.replay("BOOKING_42")).thenThrow(new EmptyResultDataAccessException(1));
        mvc.perform(post(PATH, "wrong").with(role("ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(post(PATH, "BOOKING_42").with(role("ADMIN"))).andExpect(status().isNotFound());
    }

    /** 构造通过测试安全链的指定角色。 */
    private RequestPostProcessor role(String role) {
        return jwt().jwt(token -> token.subject("21")).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
