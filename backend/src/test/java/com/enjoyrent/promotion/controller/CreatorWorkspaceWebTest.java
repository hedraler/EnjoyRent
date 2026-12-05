package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.dto.CreatorWorkspaceContracts.*;
import com.enjoyrent.promotion.service.CreatorWorkspaceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 创作者概览入口的角色和账号边界测试，使用MockMvc，不启动HTTP后端。 */
@WebMvcTest(controllers = CreatorWorkspaceController.class)
@Import({SecurityConfig.class, SecurityResponseWriter.class})
class CreatorWorkspaceWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean CreatorWorkspaceService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 未登录以及只有租客、房东或管理员角色时，不能访问creator概览。 */
    @Test void creatorRoleIsRequired() throws Exception {
        mvc.perform(get("/api/creator/overview")).andExpect(status().isUnauthorized());
        for (String role : List.of("TENANT", "OWNER", "ADMIN")) {
            mvc.perform(get("/api/creator/overview").with(jwt()
                            .jwt(token -> token.subject("42"))
                            .authorities(new SimpleGrantedAuthority("ROLE_" + role))))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    /** 当前账号只取已验证JWT，不能通过查询参数读取其他创作者统计。 */
    @Test void overviewUsesAuthenticatedCreator() throws Exception {
        when(service.overview(any(), eq("all"), eq(1), eq(5)))
                .thenReturn(new Overview(new Stats(0, 0, 0, 0, 0, 0, 0), new PageResult<>(List.of(), 1, 5, 0)));
        mvc.perform(get("/api/creator/overview?userId=999")
                        .with(jwt().jwt(token -> token.subject("42"))
                                .authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stats.publishedCount").value(0))
                .andExpect(jsonPath("$.data.posts.items").isEmpty());
        verify(service).overview(argThat(actor -> actor.userId() == 42), eq("all"), eq(1), eq(5));
    }
}
