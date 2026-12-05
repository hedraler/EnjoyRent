package com.enjoyrent.support.share;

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
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 分享接口的认证、输入和身份边界测试，使用MockMvc服务替身，不启动HTTP服务器。 */
@WebMvcTest(controllers=PostShareController.class)
@Import({SecurityConfig.class,SecurityResponseWriter.class})
class PostShareWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean PostShareService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    /** 最近聊天资料和分享写入都不能匿名调用。 */
    @Test void shareAndRecipientsRequireLogin() throws Exception {
        mvc.perform(get("/api/me/share-recipients")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/posts/7/shares").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
    /** 快捷分享默认仅查询11位本人聊天对象，不接受客户端伪造发件人。 */
    @Test void recipientsAndSenderComeFromJwt() throws Exception {
        when(service.recipients(any(),eq(""),eq(1),eq(11),eq(com.enjoyrent.support.ChatScope.PERSONAL))).thenReturn(new PageResult<>(List.of(),1,11,0));
        mvc.perform(get("/api/me/share-recipients?userId=999").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk()).andExpect(jsonPath("$.data.size").value(11));
        verify(service).recipients(argThat(actor->actor.userId()==42),eq(""),eq(1),eq(11),eq(com.enjoyrent.support.ChatScope.PERSONAL));
        mvc.perform(post("/api/posts/7/shares").with(jwt().jwt(t->t.subject("42"))).contentType("application/json")
            .content("{\"conversationIds\":[77,88],\"note\":\"看看这个帖子\",\"requestId\":\"10000000-0000-4000-8000-000000000001\",\"senderUserId\":999}")).andExpect(status().isOk());
        verify(service).share(eq(7L),argThat(value->value.conversationIds().equals(List.of(77L,88L))),argThat(actor->actor.userId()==42),eq(com.enjoyrent.support.ChatScope.PERSONAL));
    }
    /** 空收件人、非法ID及缺失UUID在进入业务前被拒绝。 */
    @Test void invalidBatchNeverReachesService() throws Exception {
        for(String input:List.of("{}","{\"conversationIds\":[],\"note\":\"\",\"requestId\":\"10000000-0000-4000-8000-000000000001\"}","{\"conversationIds\":[-1],\"note\":\"\",\"requestId\":\"10000000-0000-4000-8000-000000000001\"}","{\"conversationIds\":[77],\"note\":\"\"}"))
            mvc.perform(post("/api/posts/7/shares").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content(input)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
