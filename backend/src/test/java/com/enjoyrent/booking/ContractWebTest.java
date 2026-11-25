package com.enjoyrent.booking;

import com.enjoyrent.booking.controller.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.api.SecurityResponseWriter;
import com.enjoyrent.identity.config.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.time.LocalDate;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 合同HTTP契约与权限测试，确认签署人和付款人仅来自JWT，非法条款不会进入业务层。不启动真实HTTP服务器。 */
@WebMvcTest(controllers={ContractController.class,RentDemoController.class})
@Import({SecurityConfig.class,SecurityResponseWriter.class}) @ActiveProfiles("demo")
class ContractWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean ContractService contracts;
    @MockitoBean RentService rents;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    /** 匿名用户不能读取合同或发起签署、付款。 */
    @Test void allContractOperationsRequireLogin() throws Exception {
        mvc.perform(get("/api/contracts")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/contracts/1/sign").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/demo/rent-bills/1/pay").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(contracts,rents);
    }
    /** 即使请求附带他人用户名，签署服务收到的仍是令牌中的本人ID。 */
    @Test void signatureIdentityComesFromJwt() throws Exception {
        String hash="a".repeat(64);
        mvc.perform(post("/api/contracts/7/sign").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"version\":0,\"bodySha256\":\""+hash+"\",\"username\":\"forged\",\"tenantUserId\":999}")).andExpect(status().isOk());
        verify(contracts).sign(eq(7L),argThat(body->body.bodySha256().equals(hash)),argThat(actor->actor.userId()==42));
    }
    /** 租金付款只能携带幂等标识，伪造金额和收款方不会传入业务服务。 */
    @Test void paymentHasNoClientAmountOrRecipient() throws Exception {
        UUID id=UUID.randomUUID();
        mvc.perform(post("/api/demo/rent-bills/9/pay").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"requestId\":\""+id+"\",\"amountFen\":1,\"ownerUserId\":999}")).andExpect(status().isOk());
        verify(rents).pay(eq(9L),argThat(body->body.requestId().equals(id)),argThat(actor->actor.userId()==42));
    }
    /** 缺少付款标识、缺少合同摘要或超范围租期在进入服务前被拒绝。 */
    @Test void malformedRequestsAreRejected() throws Exception {
        mvc.perform(post("/api/demo/rent-bills/1/pay").with(jwt()).contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/contracts/1/sign").with(jwt()).contentType("application/json").content("{\"version\":0}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/bookings/1/contracts").with(jwt()).contentType("application/json").content("{\"version\":0,\"startDate\":\""+LocalDate.now()+"\",\"termMonths\":37,\"paymentCycleMonths\":1,\"monthlyRentFen\":100000}")).andExpect(status().isBadRequest());
        verifyNoInteractions(contracts,rents);
    }
}
