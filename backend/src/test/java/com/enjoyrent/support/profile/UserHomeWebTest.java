package com.enjoyrent.support.profile;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.support.*;
import com.enjoyrent.support.profile.UserHomeContracts.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 主页公开读取、本人点赞隐私及直接私信入口的MockMvc测试，不启动实际HTTP服务器。 */
@WebMvcTest(controllers={UserHomeController.class,SupportController.class})
@Import({SecurityConfig.class,SecurityResponseWriter.class})
class UserHomeWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean UserHomeService home;
    @MockitoBean SupportService support;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    /** 匿名可读头部和公开帖子，响应不包含角色、私密资料及他人点赞记录。 */
    @Test void publicReadsAreMinimal() throws Exception {
        when(home.home(9)).thenReturn(new Home(9,"reader","读者","公开简介",2,3,null,1));
        when(home.posts(9,null,1,15)).thenReturn(new PageResult<>(List.of(),1,15,0));
        mvc.perform(get("/api/users/9/home")).andExpect(status().isOk()).andExpect(jsonPath("$.data.followerCount").value(3)).andExpect(jsonPath("$.data.roles").doesNotExist()).andExpect(jsonPath("$.data.ip").doesNotExist());
        mvc.perform(get("/api/users/9/home/posts")).andExpect(status().isOk());verify(home).posts(9,null,1,15);
        mvc.perform(get("/api/users/9/home/posts").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());verify(home).posts(9,42L,1,15);
    }
    /** 本人隐藏帖子及点赞历史要求登录，伪造userId查询不能改变归属。 */
    @Test void privateListsAlwaysUseJwt() throws Exception {
        mvc.perform(get("/api/me/liked-posts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/home/posts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/liked-posts?userId=99").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        mvc.perform(get("/api/me/home/posts?userId=99").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        verify(home).liked(argThat(a->a.userId()==42),eq(1),eq(15));verify(home).mine(argThat(a->a.userId()==42),eq(1),eq(15));
    }
    /** 主页私信要求认证，USER上下文绑定目标账号，不能伪造发件人。 */
    @Test void directContactsAndDetailsRequireAuthentication() throws Exception {
        mvc.perform(post("/api/conversations").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/conversations/7")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/conversations").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"contextType\":\"USER\",\"contextId\":9,\"senderUserId\":99}")).andExpect(status().isOk());
        verify(support).contact(eq(new SupportContracts.Contact("USER",9)),argThat(a->a.userId()==42),eq(com.enjoyrent.support.ChatScope.PERSONAL));
        mvc.perform(get("/api/conversations/7").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());verify(support).conversationDetail(eq(7L),argThat(a->a.userId()==42),eq(com.enjoyrent.support.ChatScope.PERSONAL));
    }
}
