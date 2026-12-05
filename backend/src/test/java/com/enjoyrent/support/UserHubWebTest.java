package com.enjoyrent.support;
import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.support.notice.BusinessNoticeController;
import com.enjoyrent.support.notice.BusinessNoticeService;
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

/** 用户端个人中心接口边界测试。使用模拟Servlet验证JWT身份，不启动HTTP服务或访问业务数据库。 */
@WebMvcTest(controllers={UserHubController.class,BusinessNoticeController.class}) @Import({SecurityConfig.class,SecurityResponseWriter.class})
class UserHubWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean PromotionService promotion;
    @MockitoBean UserHubService service;
    @MockitoBean BusinessNoticeService notices;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    /** 私有帖子、房源收藏和未读不能匿名获取。 */
    @Test void personalDataRequiresLogin() throws Exception {
        for(String path:List.of("/api/me/posts","/api/me/favorite-properties","/api/me/unread-counts","/api/me/business-notices","/api/me/business-notices/41"))mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/me/conversations/9/read")).andExpect(status().isUnauthorized());verifyNoInteractions(promotion,service);
    }
    /** 工作台通知的列表契约仅保留通用内容和通知标识。 */
    @Test void businessInboxScopesUnreadFilterToJwtRecipient() throws Exception {
        var hint=new BusinessNoticeService.Notice(93,"来自【房东工作台】的业务消息提示","请前往【房东工作台】进行查看","WORKSPACE","房东工作台",java.time.Instant.now(),null);
        when(notices.inbox(any(),eq(1),eq(10),eq(true))).thenReturn(new BusinessNoticeService.Inbox(List.of(hint),1,10,1,1));
        mvc.perform(get("/api/me/business-notices?onlyUnread=true&userId=99").with(jwt().jwt(t->t.subject("42"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadTotal").value(1))
                .andExpect(jsonPath("$.data.items[0].workspace").value("房东工作台")).andExpect(jsonPath("$.data.items[0].subjectId").doesNotExist());
        verify(notices).inbox(argThat(a->a.userId()==42),eq(1),eq(10),eq(true));
    }
    /** 用户不能通过参数冒用别人的作者、收藏或未读身份。 */
    @Test void identityAlwaysComesFromJwt() throws Exception {
        when(promotion.myPosts(any(),eq(1),eq(12))).thenReturn(new PageResult<>(List.of(),1,12,0));
        mvc.perform(get("/api/me/posts?userId=99").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        verify(promotion).myPosts(argThat(a->a.userId()==42),eq(1),eq(12));
        mvc.perform(post("/api/me/conversations/9/read?userId=99").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        verify(service).readConversation(eq(9L),argThat(a->a.userId()==42),eq(com.enjoyrent.support.ChatScope.PERSONAL));
    }
}
