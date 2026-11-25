package com.enjoyrent.wallet;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.wallet.controller.*;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Instant;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 推广资金HTTP契约的MockMvc测试，验证登录、本人归属、演示房东权限、参数和只读边界。业务服务使用替身，不连接数据库或启动HTTP服务器。 */
@WebMvcTest(controllers={WalletController.class,WalletDemoController.class})
@Import({SecurityConfig.class,SecurityResponseWriter.class}) @ActiveProfiles("demo")
class WalletWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean WalletQueryService query;
    @MockitoBean WalletDemoService demo;
    @MockitoBean WalletSimulationPolicy simulation;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    /** 所有资金查询和演示变更均要求登录。 */
    @Test
    void anonymousWalletRequestsAreRejected() throws Exception {
        for(String path:List.of("/api/wallet","/api/wallet/transactions","/api/wallet/reservations","/api/wallet/top-up-options"))
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/demo/wallet/top-ups").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());verifyNoInteractions(query,demo,simulation);
    }

    /** 请求中的其他用户ID不能改变当前资金账户归属。 */
    @Test
    void walletOwnershipAlwaysComesFromJwt() throws Exception {
        when(query.summary(any())).thenReturn(new Summary(null,"CNY",0,0,0));
        mvc.perform(get("/api/wallet").param("userId","999").with(jwt().jwt(t->t.subject("42"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.availableFen").value(0))
                .andExpect(jsonPath("$.code").value(0));
        verify(query).summary(argThat(actor->actor.userId()==42));
    }

    /** 普通租客不能使用模拟充值，普通用户不能执行管理员核对。 */
    @Test
    void topUpAndReconciliationHaveIndependentRoleChecks() throws Exception {
        mvc.perform(post("/api/demo/wallet/top-ups").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_TENANT")))
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/wallet/reconciliation/42").with(jwt().jwt(t->t.subject("42"))))
                .andExpect(status().isForbidden());verifyNoInteractions(query,demo);
    }

    /** 充值只接受合法套餐和UUID，拒绝缺失、非套餐及无法转换的请求。 */
    @Test
    void topUpRequiresPackageAndOperationUuid() throws Exception {
        for(String body:List.of("{}","{\"packageCode\":\"SMALL\"}","{\"packageCode\":\"CUSTOM\",\"requestId\":\""+UUID.randomUUID()+"\"}","{\"packageCode\":\"SMALL\",\"requestId\":\"invalid\"}"))
            mvc.perform(post("/api/demo/wallet/top-ups").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        verifyNoInteractions(demo);
    }

    /** 即使前端额外提交金额和目标用户，业务层也只收到套餐、UUID及JWT中的本人身份。 */
    @Test
    void requestCannotSupplyCreditedAmountOrAnotherUser() throws Exception {
        UUID id=UUID.randomUUID();
        when(demo.topUp(any(),any())).thenReturn(new Transaction(1L,"SIMULATED_TOP_UP","DEMO_TOP_UP",id.toString(),10000,10000,0,"演示充值",Instant.EPOCH,List.of(new Entry("AVAILABLE",10000,10000))));
        mvc.perform(post("/api/demo/wallet/top-ups").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .contentType("application/json").content("{\"packageCode\":\"SMALL\",\"requestId\":\""+id+"\",\"amountFen\":1,\"userId\":999}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.amountFen").value(10000))
                .andExpect(jsonPath("$.code").value(0));
        verify(demo).topUp(eq(new TopUp("SMALL",id)),argThat(actor->actor.userId()==42));
    }

    /** 个人接口没有任意改余额、手工冻结或删除流水的HTTP能力。 */
    @Test
    void directBalanceAndLedgerMutationsAreNotExposed() throws Exception {
        mvc.perform(put("/api/wallet").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"availableFen\":999}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/wallet/reservations").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/wallet/transactions/1").with(jwt().jwt(t->t.subject("42"))))
                .andExpect(status().isNotFound());verifyNoInteractions(query,demo);
    }

    /** 本人充值结果确认接口使用当前身份，非法UUID统一返回400。 */
    @Test
    void confirmingTopUpIsScopedToCurrentUser() throws Exception {
        UUID id=UUID.randomUUID();
        mvc.perform(get("/api/wallet/top-ups/"+id).with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        verify(query).topUp(eq(id),argThat(actor->actor.userId()==42));
        mvc.perform(get("/api/wallet/top-ups/invalid").with(jwt().jwt(t->t.subject("42"))))
                .andExpect(status().isBadRequest());
    }
}
