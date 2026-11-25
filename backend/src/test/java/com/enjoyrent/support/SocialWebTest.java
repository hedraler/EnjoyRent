package com.enjoyrent.support;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.support.social.*;
import com.enjoyrent.support.social.SocialContracts.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 通知与关注接口的认证测试。通过MockMvc验证JWT身份边界，不启动HTTP服务或连接业务数据库。 */
@WebMvcTest(controllers=SocialController.class)
@Import({SecurityConfig.class, SecurityResponseWriter.class})
class SocialWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean SocialService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 收件箱、关注状态与所有写入均不可匿名访问。 */
    @Test void allEndpointsRequireAuthentication() throws Exception {
        mvc.perform(get("/api/activity-notifications")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/9/follow")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/users/9/follow")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/users/9/follow")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/activity-notifications/1/read")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    /** 不采信客户端传入的用户标识，收件人和操作者始终由JWT决定。 */
    @Test void recipientAndFollowerComeFromJwt() throws Exception {
        when(service.activities(eq("follows"), any(), eq(1), eq(20))).thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        mvc.perform(get("/api/activity-notifications?category=follows&userId=99").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        verify(service).activities(eq("follows"), argThat(a -> a.userId() == 42), eq(1), eq(20));
        when(service.follow(eq(9L), eq(true), any())).thenReturn(new FollowState(true, false));
        mvc.perform(put("/api/users/9/follow?userId=99").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.following").value(true));
        verify(service).follow(eq(9L), eq(true), argThat(a -> a.userId() == 42));
        mvc.perform(post("/api/activity-notifications/1/read").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk());
        verify(service).read(eq(1L), argThat(a -> a.userId() == 42));
    }
}
