package com.enjoyrent.promotion.controller;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.dto.PostCommentContracts.*;
import com.enjoyrent.promotion.service.PostCommentService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

/** 社区评论和公开主页的HTTP权限测试，使用MockMvc与服务替身，不启动真实服务器或访问数据库。 */
@WebMvcTest(controllers = PostCommentController.class)
@Import({SecurityConfig.class, SecurityResponseWriter.class})
class PostCommentWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean PostCommentService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 匿名可读评论与公开主页，响应只包含最小公开作者信息。 */
    @Test
    void publicReadsAndAuthenticatedLikeState() throws Exception {
        when(service.comments(7, null, 1, 20)).thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        when(service.profile(9)).thenReturn(new Author(9, "sample_user", "示例昵称", "公开简介"));
        mvc.perform(get("/api/posts/7/comments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/api/users/9/profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("sample_user"))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.data.roles").doesNotExist());
        mvc.perform(get("/api/users/9/posts")).andExpect(status().isOk());
        mvc.perform(get("/api/posts/7/comments").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk());
        verify(service).comments(7, 42L, 1, 20);
    }

    /** 匿名不能发布、删除、点赞或取消点赞评论。 */
    @Test
    void commentWritesRequireLogin() throws Exception {
        mvc.perform(post("/api/posts/7/comments").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/posts/7/comments/3/like")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/posts/7/comments/3/like")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/posts/7/comments/3")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    /** 普通用户可评论和回复，作者只取JWT，不接受请求体伪造的用户标识。 */
    @Test
    void writesUseJwtActorAndValidatedReply() throws Exception {
        mvc.perform(
                        post("/api/posts/7/comments")
                                .with(jwt().jwt(t -> t.subject("42")))
                                .contentType("application/json")
                                .content(
                                        "{\"body\":\"谢谢分享\",\"requestId\":\"10000000-0000-4000-8000-000000000001\",\"replyToCommentId\":3,\"authorUserId\":999}"))
                .andExpect(status().isOk());
        verify(service)
                .write(
                        eq(7L),
                        argThat(value -> value.replyToCommentId() == 3),
                        argThat(actor -> actor.userId() == 42));
        mvc.perform(put("/api/posts/7/comments/3/like").with(jwt().jwt(t -> t.subject("42"))))
                .andExpect(status().isOk());
        verify(service).like(eq(7L), eq(3L), eq(true), argThat(actor -> actor.userId() == 42));
    }

    /** 空白、过长正文、无UUID及非法回复目标在业务执行前返回参数错误。 */
    @Test
    void invalidCommentsNeverReachService() throws Exception {
        for (String body :
                List.of(
                        "{}",
                        "{\"body\":\"你好\"}",
                        "{\"body\":\" \" ,\"requestId\":\"10000000-0000-4000-8000-000000000001\"}",
                        "{\"body\":\"你好\",\"requestId\":\"10000000-0000-4000-8000-000000000001\",\"replyToCommentId\":-1}")) {
            mvc.perform(
                            post("/api/posts/7/comments")
                                    .with(jwt().jwt(t -> t.subject("42")))
                                    .contentType("application/json")
                                    .content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
}
