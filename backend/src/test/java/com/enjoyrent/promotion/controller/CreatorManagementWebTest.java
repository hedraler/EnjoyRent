package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.api.SecurityResponseWriter;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.*;
import com.enjoyrent.promotion.service.CreatorManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 新管理接口的角色边界与认证身份测试，不启动HTTP服务。 */
@WebMvcTest(controllers=CreatorManagementController.class)
@Import({SecurityConfig.class,SecurityResponseWriter.class})
class CreatorManagementWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean CreatorManagementService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 所有本人查询都拒绝匿名访问和仅有其他角色的账号。 */
    @Test
    void managementQueriesRequireCreator() throws Exception {
        for (String path:List.of("/content","/cooperations","/rewards","/rewards/42","/units/71","/units/71/entry")) {
            mvc.perform(get("/api/creator"+path)).andExpect(status().isUnauthorized());
            for (String role:List.of("TENANT","OWNER","ADMIN")) {
                mvc.perform(get("/api/creator"+path).with(jwt().jwt(t->t.subject("42"))
                        .authorities(new SimpleGrantedAuthority("ROLE_"+role)))).andExpect(status().isForbidden());
            }
        }
        verifyNoInteractions(service);
    }

    /** 多角色账号提交其他用户编号时，内容筛选仍使用登录身份。 */
    @Test
    void contentFiltersNeverChooseAnotherActor() throws Exception {
        when(service.content(any(),eq("normal"),eq("HIDDEN"),eq("采光"),eq(30),eq(2),eq(8)))
                .thenReturn(new ContentPage(Map.of("all",0L),new PageResult<>(List.of(),2,8,0)));
        mvc.perform(get("/api/creator/content?kind=normal&status=HIDDEN&keyword=采光&days=30&page=2&userId=999")
                .with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"),new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.posts.items").isEmpty());
        verify(service).content(argThat(a->a.userId()==42),eq("normal"),eq("HIDDEN"),eq("采光"),eq(30),eq(2),eq(8));
    }

    /** 解析旧合作链接只传递认证身份和路径中的出租对象编号。 */
    @Test
    void unitEntryNeverUsesQueryIdentityOrAnotherUnit() throws Exception {
        when(service.entry(any(), eq(71L))).thenReturn(new UnitEntry(9L, 71L, null, true));
        mvc.perform(get("/api/creator/units/71/entry?creatorUserId=999&userId=999&unitId=77")
                .with(jwt().jwt(t -> t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unitId").value(71))
                .andExpect(jsonPath("$.data.propertyId").value(9))
                .andExpect(jsonPath("$.data.previouslyCooperated").value(true))
                .andExpect(jsonPath("$.data.current").doesNotExist());
        verify(service).entry(argThat(a -> a.userId() == 42), eq(71L));
        verifyNoMoreInteractions(service);
    }

    /** 合作、收益与单元摘要统一按当前登录身份委派给管理服务。 */
    @Test
    void cooperationAndRewardFiltersUseVerifiedActor() throws Exception {
        var auth=jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"));
        mvc.perform(get("/api/creator/cooperations?status=expiring&keyword=71&creatorUserId=999").with(auth)).andExpect(status().isOk());
        verify(service).cooperations(argThat(a->a.userId()==42),eq("expiring"),eq("71"),eq(1),eq(8));
        mvc.perform(get("/api/creator/rewards?status=REVERSED&kind=ARRIVAL_REWARD").with(auth)).andExpect(status().isOk());
        verify(service).rewards(argThat(a->a.userId()==42),eq("ARRIVAL_REWARD"),eq("REVERSED"),eq(""),eq(1),eq(8));
        mvc.perform(get("/api/creator/rewards/51?creatorUserId=999").with(auth)).andExpect(status().isOk());
        verify(service).reward(argThat(a->a.userId()==42),eq(51L));
        mvc.perform(get("/api/creator/units/71").with(auth)).andExpect(status().isOk());
        verify(service).unit(argThat(a->a.userId()==42),eq(71L));
    }
}
