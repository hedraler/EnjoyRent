package com.enjoyrent.catalog;

import com.enjoyrent.catalog.controller.PropertyController;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.owner.controller.OwnerApplicationController;
import com.enjoyrent.owner.service.OwnerApplicationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 房东及房源接口的MVC安全测试，验证匿名边界、角色限制与请求校验。使用MockMvc和业务替身，不监听HTTP端口或连接数据库。 */
@WebMvcTest(controllers={OwnerApplicationController.class,PropertyController.class})
@Import({SecurityConfig.class,SecurityResponseWriter.class})
class OwnerCatalogWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean OwnerApplicationService owners;
    @MockitoBean PropertyService properties;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 公开浏览接受匿名请求，并返回统一格式的分页响应。 */
    @Test
    void publicBrowseIsAnonymous() throws Exception {
        when(properties.browse("","","",1,12)).thenReturn(new PageResult<>(List.of(),1,12,0));
        mvc.perform(get("/api/properties")).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.code").value(0));
    }

    /** 匿名请求无法查询本人材料、房源管理或管理员队列。 */
    @Test
    void privateRoutesRequireAuthentication() throws Exception {
        for(String path:List.of("/api/owner-applications","/api/owner/properties","/api/owner/housing-applications","/api/admin/housing-applications","/api/admin/owner-applications","/api/admin/properties"))
            mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40101));
        verifyNoInteractions(owners,properties);
    }

    /** 普通租客不能进入房东管理和管理员接口，避免仅靠前端隐藏按钮授权。 */
    @Test
    void tenantCannotManageOwnerOrAdminResources() throws Exception {
        for(String path:List.of("/api/owner/properties","/api/owner/housing-applications","/api/admin/housing-applications","/api/admin/owner-applications","/api/admin/properties"))
            mvc.perform(get(path).with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_TENANT"))))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40301));
        verifyNoInteractions(owners,properties);
    }

    /** 发布接口仅向房东开放，匿名、租客以及未兼任房东的管理员均不能创建房源。 */
    @Test
    void publishingRequiresOwnerRole() throws Exception {
        mvc.perform(post("/api/owner/properties").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        for (String role : List.of("ROLE_TENANT", "ROLE_ADMIN")) {
            mvc.perform(post("/api/owner/properties").with(jwt().jwt(t -> t.subject("42")).authorities(new SimpleGrantedAuthority(role)))
                    .contentType("application/json").content("{}"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(properties);
    }

    /** 只有对应角色的请求被转交给管理服务，服务仍需检查具体对象归属。 */
    @Test
    void correctRolesReachControllers() throws Exception {
        when(properties.managed(any(),eq(false),eq(""),eq(1),eq(10))).thenReturn(new PageResult<>(List.of(),1,10,0));
        mvc.perform(get("/api/owner/properties").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER"))))
                .andExpect(status().isOk());
        when(owners.queue(any(),eq("PENDING"),eq(1),eq(10))).thenReturn(new PageResult<>(List.of(),1,10,0));
        mvc.perform(get("/api/admin/owner-applications").with(jwt().jwt(t->t.subject("99")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    /** 空材料、非法文件ID和空审核原因在调用业务前被拒绝。 */
    @Test
    void invalidOwnerInputsReturnUniform400() throws Exception {
        for(String body:List.of("{}","{\"legalName\":\"虚构\",\"identityFileIds\":[]}","{\"legalName\":\"虚构\",\"identityFileIds\":[-1]}"))
            mvc.perform(post("/api/owner-applications").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        mvc.perform(post("/api/admin/owner-applications/1/review").with(jwt().jwt(t->t.subject("99")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                        .contentType("application/json").content("{\"approve\":false,\"reason\":\" \"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(owners,properties);
    }

    /** 非法房源输入与类型转换使用统一错误响应，避免漏掉嵌套对象约束。 */
    @Test
    void invalidPropertyInputsReturnUniform400() throws Exception {
        mvc.perform(post("/api/owner/properties").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        mvc.perform(get("/api/properties/not-a-number")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/owner/properties/1/submit").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/properties/1/review").with(jwt().jwt(t->t.subject("99")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                        .contentType("application/json").content("{\"version\":0,\"reason\":\"缺少明确决定\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(properties);
    }
}
