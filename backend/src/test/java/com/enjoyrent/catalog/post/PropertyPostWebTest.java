package com.enjoyrent.catalog.post;

import com.enjoyrent.catalog.post.PropertyPostContracts.*;
import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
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

/** 房源帖子接口的安全边界测试，使用MockMvc与服务替身，不启动HTTP后端或访问业务数据库。 */
@WebMvcTest(controllers=PropertyPostController.class)
@Import({SecurityConfig.class, SecurityResponseWriter.class})
class PropertyPostWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean PropertyPostService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 匿名只读取公开昵称、计数与评论，响应不含实名和认证材料。 */
    @Test void publicReadsAllowAnonymous() throws Exception {
        when(service.social(7L, null)).thenReturn(new Social(new Author(9, "窗边的房东", "喜欢阳光"), 1, 2, 0, false, false));
        when(service.comments(7, 1, 20,null)).thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        mvc.perform(get("/api/properties/7/social")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.owner.displayName").value("窗边的房东"))
                .andExpect(jsonPath("$.data.owner.legalName").doesNotExist());
        mvc.perform(get("/api/properties/7/comments")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    /** 点赞、收藏和评论写入均要求JWT登录，匿名不能建立互动关系。 */
    @Test void writesRequireAuthentication() throws Exception {
        for (String path : List.of("/api/properties/7/like", "/api/properties/7/favorite")) {
            mvc.perform(put(path)).andExpect(status().isUnauthorized());
            mvc.perform(delete(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/properties/7/comments").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    /** 本人互动状态与写入身份取自JWT，而不信任客户端附带的账号字段。 */
    @Test void actorComesFromJwt() throws Exception {
        mvc.perform(get("/api/properties/7/social").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk());
        verify(service).social(7, 42L);
        mvc.perform(put("/api/properties/7/like").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk());
        verify(service).react(eq(7L), eq(false), eq(true), argThat(actor -> actor.userId() == 42));
    }

    /** 空评论、缺失幂等标识和格式错误的UUID在进入业务前被拒绝。 */
    @Test void invalidCommentsAreRejected() throws Exception {
        for (String input : List.of("{}", "{\"body\":\"你好\"}", "{\"body\":\" \" ,\"requestId\":\"bad\"}")) {
            mvc.perform(post("/api/properties/7/comments").with(jwt().jwt(t -> t.subject("42")))
                    .contentType("application/json").content(input)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
}
