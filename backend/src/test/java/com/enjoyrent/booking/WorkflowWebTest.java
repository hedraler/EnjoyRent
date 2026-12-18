package com.enjoyrent.booking;
import com.enjoyrent.booking.controller.BookingController;
import com.enjoyrent.booking.controller.BookingRescheduleController;
import com.enjoyrent.booking.controller.BookingDemoController;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.BookingRescheduleService;
import com.enjoyrent.booking.service.ContractService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.dto.*;
import com.enjoyrent.promotion.service.*;
import com.enjoyrent.promotion.controller.*;
import com.enjoyrent.support.*;
import com.enjoyrent.owner.workspace.OwnerWorkspaceService;
import com.enjoyrent.owner.workspace.OwnerWorkspaceController;
import com.enjoyrent.support.notice.BusinessNoticeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 业务全流程的HTTP权限与输入契约测试，验证公开浏览、受保护变更和不可冒充的请求身份。使用MockMvc和服务替身，不启动真实HTTP服务器或访问数据库。 */
@WebMvcTest(controllers={PromotionController.class,CreatorApplicationController.class,BookingController.class,BookingRescheduleController.class,BookingDemoController.class,SupportController.class,OwnerWorkspaceController.class,WorkflowWebTest.CreatorArea.class})
@Import({SecurityConfig.class,SecurityResponseWriter.class,WorkflowWebTest.CreatorArea.class}) @ActiveProfiles("demo")
class WorkflowWebTest {
    /** 仅测试上下文注册的创作者接口，验证命名空间规则覆盖未来接口及各HTTP方法。 */
    @RestController
    static class CreatorArea {
        /** 允许各HTTP方法到达业务入口，实际角色准入由真实安全过滤链判断。 */
        @RequestMapping("/api/creator/access-probe")
        public ApiResponse<Void> access(){return ApiResponse.success();}
    }
    @Autowired MockMvc mvc;
    @MockitoBean CooperationService cooperations;
    @MockitoBean CreatorApplicationService creatorApplications;
    @MockitoBean CommunityPostService posts;
    @MockitoBean PromotionSourceService sources;
    @MockitoBean DiscoveryService discovery;
    @MockitoBean OwnerWorkspaceService ownerWorkspace;
    @MockitoBean ContractService ownerContracts;
    @MockitoBean BusinessNoticeService ownerInbox;

    /** 认证先于工作台查询，其他身份无法访问；合法请求使用令牌中的房东编号与查询参数。 */
    @Test void ownerWorkspaceChecksRoleAndForwardsTrustedIdentity() throws Exception {
        String url = "/api/owner/workspace/overview";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).with(jwt().jwt(t -> t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ownerWorkspace);
        mvc.perform(get(url).param("day", "1").param("page", "2").param("ownerUserId", "999")
                .with(jwt().jwt(t -> t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER"))))
                .andExpect(status().isOk());
        verify(ownerWorkspace).overview(argThat(actor -> actor.userId() == 42), eq(1), eq(2), eq(3));
    }
    /** 创作者专属发布接口继承角色限制，并把无图片请求交给强制合作的服务入口。 */
    @Test void creatorPublishUsesProtectedPromotionEntry() throws Exception {
        String body="{\"title\":\"推广标题\",\"body\":\"正文\",\"photoFileIds\":[],\"cooperationId\":3}";
        mvc.perform(post("/api/creator/posts").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/creator/posts").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_TENANT"))).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/creator/posts").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))).contentType("application/json").content(body)).andExpect(status().isOk());
        verify(posts).publishPromotion(argThat(input->input.photoFileIds().isEmpty() && input.cooperationId()==3L),argThat(actor->actor.userId()==42));
        verify(posts,never()).publish(any(),any());
    }
    /** 核对公开房间的关联帖接口同时传递房源、出租单元和分页条件。 */
    @Test void publicUnitPostsBindBothIdsAndPagination() throws Exception {
        String path = "/api/properties/9/units/11/posts";
        when(discovery.unitPosts(9, 11, 2, 3)).thenReturn(new PageResult<>(List.of(), 2, 3, 0));
        mvc.perform(get(path).param("page", "2").param("size", "3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.page").value(2));
        verify(discovery).unitPosts(9, 11, 2, 3);
        mvc.perform(get(path)).andExpect(status().isOk());
        verify(discovery).unitPosts(9, 11, 1, 6);
    }

    /** 匿名可搜索推广帖，历史写入受登录保护，查询身份只能来自JWT。 */
    @Test void discoveryHistoryIsScopedToAuthenticatedViewer() throws Exception {
        mvc.perform(get("/api/discovery/posts")).andExpect(status().isOk());
        mvc.perform(put("/api/posts/5/view")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/properties/7/view")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/posts/5/view").with(jwt().jwt(t->t.subject("42")))).andExpect(status().isOk());
        mvc.perform(put("/api/properties/7/view").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"userId\":999}")).andExpect(status().isOk());
        verify(discovery).viewPost(eq(5L),argThat(actor->actor.userId()==42));
        verify(discovery).viewProperty(eq(7L),argThat(actor->actor.userId()==42));
    }
    @MockitoBean BookingService bookings;
    @MockitoBean BookingRescheduleService reschedules;
    @MockitoBean LeaseService leases;
    @MockitoBean RewardService rewards;
    @MockitoBean SupportService support;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;
    /** 拒绝缺失的审批结论和未同意的冲正，并核实所见奖励版本传到业务层。 */
    @Test void decisionsMustBeExplicitAndReversalRequiresApproval() throws Exception {
        var admin=jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
        for(String path:List.of("/api/admin/intents/2/review","/api/admin/rewards/2/review",
                "/api/admin/rewards/2/reverse","/api/cooperations/2/decision")){
            mvc.perform(post(path).with(admin).contentType("application/json")
                    .content("{\"version\":0,\"reason\":\"已核查相关记录和双方提交的材料\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        }
        mvc.perform(post("/api/admin/rewards/2/reverse").with(admin).contentType("application/json")
                .content("{\"version\":0,\"reason\":\"暂不冲正本次已完成结算的奖励\",\"approve\":false}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(rewards,leases,cooperations);
        mvc.perform(post("/api/admin/rewards/2/reverse").with(admin).contentType("application/json")
                .content("{\"version\":82,\"reason\":\"已核查相关记录和双方提交的材料\",\"approve\":true}"))
                .andExpect(status().isOk());
        verify(rewards).reverse(eq(2L), eq(new com.enjoyrent.booking.dto.BookingContracts.Decision(
                82, true, "已核查相关记录和双方提交的材料")), argThat(actor -> actor.userId() == 42));
    }
    /** 改约使用认证账号、非负版本和有效时间，忽略提交方伪造的用户编号。 */
    @Test void rescheduleRequiresLoginPositiveVersionAndCurrentParticipant() throws Exception {
        var path="/api/bookings/15/reschedule";
        var body="""
                {"version":4,"startsAt":"2028-01-02T07:30:00Z","reason":"改到周末看房","userId":989}
                """;
        mvc.perform(post(path).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        for(String invalid:List.of(body.replace("改到周末看房","  "),body.replace("4,","-1,"),
                body.replace("\"version\":4,",""),body.replace("2028-01-02T07:30:00Z","未选择"))) {
            mvc.perform(post(path).with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(reschedules);
        mvc.perform(post(path).with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content(body))
                .andExpect(status().isOk());
        verify(reschedules).request(eq(15L),argThat(r->r.version()==4 && r.reason().equals("改到周末看房")),
                argThat(a->a.userId()==42));
        for(String decision:List.of("accept","reject","cancel")) {
            mvc.perform(post(path+"/"+decision).with(jwt().jwt(t->t.subject("42")))
                    .contentType("application/json").content("{\"version\":5}")).andExpect(status().isOk());
            verify(reschedules).decide(eq(15L),eq(decision),eq(5L),argThat(a->a.userId()==42));
        }
    }
    /** 本人申诉与预约款按登录账号过滤，结案意见去除首尾空格后仍应满足长度限制。 */
    @Test void personalCaseAndDepositApisUseAuthenticatedReporterAndValidateStrippedText() throws Exception {
        for(String path:List.of("/api/me/support-cases","/api/me/support-cases/55","/api/me/deposit-transactions")){
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).param("page","2").param("size","5").param("reporterUserId","999")
                    .with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                    .andExpect(status().isOk());
        }
        verify(support).myCases(argThat(actor->actor.userId()==42),eq(2),eq(5));
        verify(support).myDeposits(argThat(actor->actor.userId()==42),eq(2),eq(5));
        verify(support).myCase(eq(55L),argThat(actor->actor.userId()==42));
        mvc.perform(post("/api/support-cases").with(jwt().jwt(t->t.subject("42"))).contentType("application/json")
                .content("""
                        {"subjectType":"POST","subjectId":3,"reason":"     过短    ","evidenceFileIds":[]}
                        """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        verify(support,never()).report(any(),any());
    }
    /** 核实租金排序作为分页查询条件传给找房服务。 */
    @Test void rentSortReachesDiscoveryBeforePagination() throws Exception {
        mvc.perform(get("/api/discovery/posts").param("sort","rentAsc").param("page","3").param("size","2"))
                .andExpect(status().isOk());
        verify(discovery).find("","","","","",null,null,"rentAsc",3,2,null);
    }
    /** 提交创作者申请只取当前登录账号，客户端提供的账号字段不能影响归属。 */
    @Test void creatorApplicationUsesCurrentIdentity() throws Exception {
        mvc.perform(post("/api/me/creator-enrollment")).andExpect(status().isUnauthorized());
        String body = """
                {"displayName":"测试创作者","bio":"租住分享","agreeRules":true,"sampleType":"DRAFT",
                 "draftTitle":"现场手记","draftBody":"这次看房记录了朝向与通勤时间。","requestId":"%s","userId":999}
                """.formatted(UUID.randomUUID());
        for(String role:List.of("TENANT","OWNER")){
            mvc.perform(post("/api/me/creator-enrollment").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_"+role))).contentType("application/json")
                .content(body)).andExpect(status().isOk());
        }
        verify(creatorApplications,times(2)).submit(any(),argThat(actor->actor.userId()==42));
    }
    /** 创作者命名空间统一要求实际创作者角色，其他角色不隐式获得权限，多身份账号可正常访问。 */
    @Test void creatorNamespaceRequiresCreatorAcrossMethods() throws Exception {
        for(HttpMethod method:List.of(HttpMethod.GET,HttpMethod.POST,HttpMethod.PUT,HttpMethod.PATCH,HttpMethod.DELETE)){
            mvc.perform(request(method,"/api/creator/access-probe")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40101));
            for(String role:List.of("TENANT","OWNER","ADMIN")){
                mvc.perform(request(method,"/api/creator/access-probe").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_"+role))))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40301));
            }
            mvc.perform(request(method,"/api/creator/access-probe").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
            mvc.perform(request(method,"/api/creator/access-probe").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_OWNER"),new SimpleGrantedAuthority("ROLE_CREATOR"))))
                .andExpect(status().isOk());
        }
        verifyNoInteractions(cooperations,posts,sources);
    }
    /** 旧入驻路径不保留免角色别名，未确认推广规则的请求不进入业务层。 */
    @Test void removedEnrollmentRouteAndInvalidConsentCannotEnroll() throws Exception {
        mvc.perform(post("/api/creator/enroll").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_TENANT"))))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/creator/enroll").with(jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/me/creator-enrollment").with(jwt().jwt(t->t.subject("42"))).contentType("application/json")
            .content("""
                    {"displayName":"测试创作者","agreeRules":false,"sampleType":"DRAFT","draftBody":"样稿正文","requestId":"%s"}
                    """.formatted(UUID.randomUUID()))).andExpect(status().isBadRequest());
        verifyNoInteractions(creatorApplications,cooperations,posts,sources);
    }
    /** 匿名可读公开帖子和分间出租状态，但不能读取任何私有业务列表。 */
    @Test void publicAndPrivateReadsAreSeparated() throws Exception {when(posts.browse(anyString(),anyInt(),anyInt())).thenReturn(new PageResult<>(List.of(),1,12,0));when(bookings.availability(1)).thenReturn(List.of());mvc.perform(get("/api/posts")).andExpect(status().isOk());mvc.perform(get("/api/properties/1/availability")).andExpect(status().isOk());for(String path:List.of("/api/bookings","/api/intents","/api/rewards","/api/notifications","/api/support-cases","/api/conversations"))mvc.perform(get(path)).andExpect(status().isUnauthorized());}
    /** 普通账号不能绕过安全链调用管理员业务核查或审计入口。 */
    @Test void adminEndpointsRequireActualAdminRole() throws Exception {for(String path:List.of("/api/admin/bookings/1/review","/api/admin/intents/1/review","/api/admin/rewards/1/review","/api/admin/support-cases/1/resolve"))mvc.perform(post(path).with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{}" )).andExpect(status().isForbidden());verifyNoInteractions(bookings,leases,rewards,support);}
    /** 提交请求不能指定另一个租客身份，业务层只收到认证JWT中的本人ID。 */
    @Test void bookingIdentityCannotBeSuppliedByBody() throws Exception {String body="{\"unitId\":1,\"startsAt\":\"2026-12-01T08:00:00Z\",\"requestId\":\""+UUID.randomUUID()+"\",\"tenantUserId\":999}";mvc.perform(post("/api/bookings").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));verify(bookings).create(any(),argThat(actor->actor.userId()==42));}
    /** 缺失UUID、非法到场码和未声明完成签约的请求在调用业务前被拒绝。 */
    @Test void invalidInputsNeverReachDomainServices() throws Exception {mvc.perform(post("/api/bookings").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"unitId\":1,\"startsAt\":\"2026-12-01T08:00:00Z\"}")).andExpect(status().isBadRequest());mvc.perform(post("/api/bookings/1/verify").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"version\":0,\"code\":\"short\"}")).andExpect(status().isBadRequest());mvc.perform(post("/api/intents/1/confirm").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"version\":0,\"signed\":false,\"firstRentPaid\":true,\"evidenceFileIds\":[1]}")).andExpect(status().isBadRequest());verifyNoInteractions(bookings,leases);}
    /** 演示付款不接受可改变金额的输入，租客身份和目标预约只来自凭证及路径。 */
    @Test void simulatedDepositHasNoClientAmount() throws Exception {mvc.perform(post("/api/demo/bookings/7/pay").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"amountFen\":1,\"tenantUserId\":999}")).andExpect(status().isOk());verify(bookings).pay(eq(7L),argThat(actor->actor.userId()==42));}
    /** 未登录用户不能伪造来源点击，登录点击也不能提交自选创作者ID。 */
    @Test void sourceIdentityAlwaysComesFromJwt() throws Exception {mvc.perform(post("/api/posts/5/touch")).andExpect(status().isUnauthorized());mvc.perform(post("/api/posts/5/touch").with(jwt().jwt(t->t.subject("42"))).contentType("application/json").content("{\"creatorUserId\":999}")).andExpect(status().isOk());verify(sources).touch(eq(5L),argThat(actor->actor.userId()==42));}
}
