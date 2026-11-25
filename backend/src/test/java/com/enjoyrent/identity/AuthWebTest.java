package com.enjoyrent.identity;

import com.enjoyrent.common.api.SecurityResponseWriter;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.identity.controller.*;
import com.enjoyrent.identity.dto.*;
import com.enjoyrent.identity.mapper.*;
import com.enjoyrent.identity.model.AppUser;
import com.enjoyrent.identity.service.*;
import com.enjoyrent.infrastructure.file.controller.FileController;
import com.enjoyrent.infrastructure.file.dto.FileResponse;
import com.enjoyrent.infrastructure.file.model.FileActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileService;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockMultipartFile;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 认证及文件接口的MVC安全测试，负责验证双Token协议、接口权限、参数校验和统一错误响应。
 * 使用真实RSA签名、安全过滤链及部分认证服务，通过MockMvc模拟请求；数据库、登录存储和文件服务等依赖使用隔离替身，不启动HTTP服务器。
 */
@WebMvcTest(controllers = {AuthController.class, TokenController.class, FileController.class})
@Import({SecurityConfig.class, JwtConfig.class, JwtUserConverter.class,
        SecurityResponseWriter.class, TokenLoginService.class, JwtTokenService.class, PasswordConfig.class})
class AuthWebTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;
    @MockitoBean AppUserMapper users;
    @MockitoBean UserRoleMapper roles;
    @MockitoBean LoginSessionStore sessions;
    @MockitoBean LoginRateLimiter limiter;
    @MockitoBean AuthService registration;
    @MockitoBean FileService files;

    private AppUser user;
    private final Map<String, State> states = new ConcurrentHashMap<>();
    /**
     * 认证Web测试的内存登录记录，承载用户ID、刷新凭证哈希及到期时间。
     * 供LoginSessionStore测试替身模拟登录创建、状态检查、轮换和撤销行为。
     */
    private record State(long uid, String hash, long expires) { }
    /**
     * 认证Web测试的双Token结果载体，保存测试登录获得的访问凭证和刷新凭证。
     * 供同一用例中的业务访问、刷新及退出请求复用，不参与实际应用业务。
     */
    private record Login(String access, String refresh) { }

    /**
     * 生成临时测试RSA密钥并注册密钥目录，避免测试读取或修改实际开发密钥。
     *
     * @param registry 测试上下文的动态配置注册器
     * @throws Exception RSA生成或临时文件写入失败
     */
    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) throws Exception {
        Path directory = Files.createTempDirectory("enjoy-rent-jwt-test-");
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        pem(directory.resolve("jwt-private.pem"), "PRIVATE KEY", pair.getPrivate().getEncoded());
        pem(directory.resolve("jwt-public.pem"), "PUBLIC KEY", pair.getPublic().getEncoded());
        registry.add("app.auth.key-directory", directory::toString);
    }

    /**
     * 将测试密钥字节写为PEM文件，并登记JVM退出时清理临时目录和文件。
     *
     * @param file 目标临时文件
     * @param type PEM标记类型
     * @param value DER编码的密钥字节
     * @throws Exception 测试密钥文件写入失败
     */
    private static void pem(Path file, String type, byte[] value) throws Exception {
        Files.writeString(file, "-----BEGIN " + type + "-----\n"
                + Base64.getEncoder().encodeToString(value) + "\n-----END " + type + "-----");
        file.getParent().toFile().deleteOnExit();
        file.toFile().deleteOnExit();
    }

    /**
     * 为每个测试重置用户、角色及内存登录状态，并配置Mapper和Redis登录存储的隔离替身。
     */
    @BeforeEach
    void setup() {
        states.clear();
        user = new AppUser();
        user.setId(42L);
        user.setUsername("tenant_demo");
        user.setPasswordHash(passwords.encode("RentDemo123!"));
        user.setEnabled(true);
        when(users.selectOne(any())).thenReturn(user);
        when(users.selectById(42L)).thenReturn(user);
        when(roles.findRoles(42L)).thenReturn(List.of("TENANT"));
        doAnswer(call -> {
            String sid = call.getArgument(0);
            states.put(sid, new State(call.getArgument(1), call.getArgument(2),
                    System.currentTimeMillis() + ((Duration) call.getArgument(3)).toMillis()));
            return null;
        }).when(sessions).create(anyString(), anyLong(), anyString(), any());
        when(sessions.remaining(anyString())).thenAnswer(call -> {
            State state = states.get(call.getArgument(0));
            return Duration.ofMillis(state == null ? 0 : Math.max(0, state.expires - System.currentTimeMillis()));
        });
        when(sessions.active(anyString(), anyLong())).thenAnswer(call -> {
            State state = states.get(call.getArgument(0));
            return state != null && state.uid == (long) call.getArgument(1)
                    && state.expires > System.currentTimeMillis();
        });
        when(sessions.rotate(anyString(), anyString(), anyString())).thenAnswer(call -> {
            String sid = call.getArgument(0);
            State state = states.get(sid);
            if (state == null) return "";
            if (!state.hash.equals(call.getArgument(1))) {
                states.remove(sid);
                return "";
            }
            states.put(sid, new State(state.uid, call.getArgument(2), state.expires));
            return Long.toString(state.uid);
        });
        doAnswer(call -> { states.remove(call.getArgument(0)); return null; })
                .when(sessions).revoke(anyString());
    }

    /**
     * 验证未提供访问凭证和提供损坏Bearer凭证时，受保护接口均返回HTTP 401统一响应。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void anonymousAndMalformedBearerReturn401Json() throws Exception {
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.data").hasJsonPath())
                .andExpect(jsonPath("$.data").value(nullValue()));
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 验证登录返回JSON双Token、不创建Cookie或HTTP会话，且登录存储只保存刷新凭证哈希。
     *
     * @throws Exception MockMvc请求或JSON解析失败
     */
    @Test
    void loginReturnsBothTokensWithoutCsrfCookieOrHttpSession() throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType("application/json").content(credentials("RentDemo123!")))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("成功"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(900))
                .andExpect(jsonPath("$.data.user.roles[0]").value("TENANT"))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty()).andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("passwordHash", "RentDemo123!");
        // Redis保存的是刷新凭证哈希，不能是响应中的明文凭证。
        String refresh = refresh(result);
        assertThat(states.values()).allSatisfy(state ->
                assertThat(state.hash).hasSize(64).isNotEqualTo(refresh));
    }

    /**
     * 验证注册接口在不提交CSRF Token的情况下仍可匿名创建账号并返回HTTP 201。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void registrationStillWorksWithoutCsrf() throws Exception {
        when(registration.register(any())).thenReturn(new RegisterResponse(43L, "new_user", List.of("TENANT")));
        mvc.perform(post("/api/auth/register").contentType("application/json")
                        .content("{\"username\":\"new_user\",\"password\":\"RentDemo123!\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("成功"))
                .andExpect(jsonPath("$.data.id").value(43));
    }

    /**
     * 验证刷新与退出严格要求合法JSON请求体，拒绝缺失、空白、超长凭证以及Cookie或URL参数替代。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void refreshAndLogoutRequireValidatedJsonBody() throws Exception {
        for (String path : List.of("/api/auth/refresh", "/api/auth/logout")) {
            mvc.perform(post(path)).andExpect(status().isBadRequest());
            for (String body : List.of("{}", "{\"refreshToken\":null}",
                    "{\"refreshToken\":\" \"}", tokenBody("x".repeat(257)), "{")) {
                mvc.perform(post(path).contentType("application/json").content(body))
                        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
            }
        }
        Login login = login();
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("ER_REFRESH", login.refresh)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/refresh").param("refreshToken", login.refresh))
                .andExpect(status().isBadRequest());
        // Access Token不能代替Refresh Token。
        mvc.perform(post("/api/auth/refresh").contentType("application/json").content(tokenBody(login.access)))
                .andExpect(status().isBadRequest()); // JWT超过刷新凭证请求体的最大长度。
    }

    /**
     * 验证密码错误、未知账号和停用账号使用同一认证失败响应，且都不会创建登录记录。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void wrongPasswordUnknownAndDisabledAccountShareFailure() throws Exception {
        badLogin("wrong-password");
        user.setEnabled(false);
        badLogin("RentDemo123!");
        when(users.selectOne(any())).thenReturn(null);
        badLogin("RentDemo123!");
        verify(sessions, never()).create(anyString(), anyLong(), anyString(), any());
    }

    /**
     * 验证业务接口只接受请求头中的访问JWT，拒绝Cookie、URL参数和Refresh Token作为身份凭证。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void businessApiAcceptsOnlyAccessBearerNotCookieQueryOrRefresh() throws Exception {
        Login login = login();
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(42));
        mvc.perform(get("/api/me").cookie(new Cookie("ER_REFRESH", login.refresh)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").param("access_token", login.access))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.refresh))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 验证刷新会更新两个Token，旧刷新凭证重用会使新访问Token对应的整次登录失效。
     *
     * @throws Exception MockMvc请求或JSON解析失败
     */
    @Test
    void refreshRotatesBothTokensAndReplayRevokesEntireLogin() throws Exception {
        Login login = login();
        MvcResult refreshed = mvc.perform(post("/api/auth/refresh")
                        .contentType("application/json").content(tokenBody(login.refresh))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer expired-and-ignored-on-refresh"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE)).andReturn();
        assertThat(refresh(refreshed)).isNotEqualTo(login.refresh);
        String newAccess = access(refreshed);
        assertThat(newAccess).isNotEqualTo(login.access);
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + newAccess))
                .andExpect(status().isOk());
        mvc.perform(post("/api/auth/refresh").contentType("application/json").content(tokenBody(login.refresh)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + newAccess))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 验证退出可重复调用、不会设置Cookie，并立即拒绝该次登录的访问和刷新凭证。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void logoutImmediatelyInvalidatesAccessAndRefreshAndIsIdempotent() throws Exception {
        Login login = login();
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/auth/logout").contentType("application/json").content(tokenBody(login.refresh)))
                    .andExpect(status().isOk()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.message").value("成功"))
                    .andExpect(jsonPath("$.data").hasJsonPath())
                    .andExpect(jsonPath("$.data").value(nullValue()));
        }
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").contentType("application/json").content(tokenBody(login.refresh)))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 验证退出一个登录记录不会影响同账号另一次独立登录的访问权限。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void logoutDoesNotRevokeOtherIndependentLogins() throws Exception {
        Login first = login();
        Login second = login();
        mvc.perform(post("/api/auth/logout").contentType("application/json").content(tokenBody(first.refresh)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + second.access))
                .andExpect(status().isOk());
    }

    /**
     * 验证角色变更和账号停用对已有JWT立即生效，避免访问凭证固化已经撤销的权限。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void rolesAndAccountStatusAreReadAgainForEveryRequest() throws Exception {
        Login login = login();
        mvc.perform(get("/api/admin/example").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40301));
        when(roles.findRoles(42L)).thenReturn(List.of("ADMIN"));
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.roles[0]").value("ADMIN"));
        user.setEnabled(false);
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 模拟Redis登录状态查询失败，验证认证不会降级放行，而是返回HTTP 503。
     *
     * @throws Exception MockMvc请求执行失败
     */
    @Test
    void unavailableRedisDoesNotPermitAccess() throws Exception {
        Login login = login();
        when(sessions.active(anyString(), anyLong()))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(50301));
    }

    /**
     * 验证刷新请求与Token响应的字符串摘要隐藏凭证，减少直接打印DTO泄露Token的风险。
     */
    @Test
    void credentialDtosRedactBothTokensFromToString() {
        assertThat(new RefreshTokenRequest("refresh-secret").toString()).doesNotContain("refresh-secret");
        assertThat(new TokenResponse("access-secret", "refresh-secret", "Bearer", 900, null).toString())
                .doesNotContain("access-secret", "refresh-secret");
    }

    /** 验证匿名上传与元数据查询被安全链拒绝，公开内容仍可经文件服务授权后读取。 */
    @Test
    void fileEndpointsRequireLoginExceptAuthorizedPublicContent() throws Exception {
        mvc.perform(multipart("/api/files").file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1}))
                        .param("purpose", "OWNER_IDENTITY"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/files/7")).andExpect(status().isUnauthorized());
        when(files.content(eq(7L), isNull())).thenReturn(new FileService.Download(
                new ByteArrayResource(new byte[]{1, 2, 3}), "image/png", "public.png", 3, true));
        mvc.perform(get("/api/files/7/content")).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
        mvc.perform(head("/api/files/7/content")).andExpect(status().isOk());
    }

    /** 验证业务异常在保留HTTP 404的同时写出统一JSON错误体。 */
    @Test
    void fileNotFoundReturnsUniform404() throws Exception {
        when(files.content(eq(7L), isNull()))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在"));

        mvc.perform(get("/api/files/7/content"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.message").value("文件不存在"))
                .andExpect(jsonPath("$.data").hasJsonPath())
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    /** 验证上传者只能来自已验JWT，额外提交的用户ID或公开标志不能覆盖服务端身份。 */
    @Test
    void fileUploadUsesAuthenticatedUserInsteadOfRequestOwnerFields() throws Exception {
        Login login = login();
        var actor = new FileActor(42L, false);
        when(files.upload(any(), eq(FilePurpose.OWNER_IDENTITY), eq(actor))).thenReturn(
                new FileResponse(7L, "proof.png", "image/png", 3, "OWNER_IDENTITY", "PRIVATE", "READY", "/api/files/7/content"));
        mvc.perform(multipart("/api/files").file(new MockMultipartFile("file", "proof.png", "image/png", new byte[]{1}))
                        .param("purpose", "OWNER_IDENTITY").param("uploaderUserId", "999").param("visibility", "PUBLIC")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + login.access))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.visibility").value("PRIVATE"))
                .andExpect(jsonPath("$.data.storageKey").doesNotExist());
        verify(files).upload(any(), eq(FilePurpose.OWNER_IDENTITY), eq(actor));
    }

    /** 验证缺少文件或用途、非法枚举以及非法文件ID都返回统一参数错误。 */
    @Test
    void invalidFileRequestParametersReturn400() throws Exception {
        Login login = login();
        String bearer = "Bearer " + login.access;
        mvc.perform(multipart("/api/files").param("purpose", "OWNER_IDENTITY")
                        .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isBadRequest());
        for (String purpose : List.of("", "INVALID")) {
            mvc.perform(multipart("/api/files").file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1}))
                            .param("purpose", purpose).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        }
        mvc.perform(get("/api/files/not-a-number").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
    }

    /** 验证不支持的请求类型、请求过大和multipart解析异常各自返回固定JSON错误。 */
    @Test
    void multipartAndMediaTypeErrorsUseUniformResponses() throws Exception {
        Login login = login();
        String bearer = "Bearer " + login.access;
        mvc.perform(post("/api/files").contentType("application/json").content("{}")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value(41501));
        when(files.upload(any(), any(), any())).thenThrow(new org.springframework.web.multipart.MaxUploadSizeExceededException(1));
        mvc.perform(multipart("/api/files").file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1}))
                        .param("purpose", "OWNER_IDENTITY").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value(41301));
        doThrow(new org.springframework.web.multipart.MultipartException("bad boundary")).when(files).upload(any(), any(), any());
        mvc.perform(multipart("/api/files").file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1}))
                        .param("purpose", "OWNER_IDENTITY").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
    }

    /**
     * 执行一次测试账号登录，并从成功JSON中取出双Token供后续场景复用。
     *
     * @return 当前测试登录的访问和刷新凭证
     * @throws Exception MockMvc调用或JSON解析失败
     */
    private Login login() throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType("application/json").content(credentials("RentDemo123!")))
                .andExpect(status().isOk()).andReturn();
        return new Login(access(result), refresh(result));
    }

    /**
     * 从统一成功响应中提取accessToken字段。
     *
     * @param result MockMvc请求结果
     * @return 访问JWT字符串
     * @throws Exception 响应JSON解析失败
     */
    private String access(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
    }

    /**
     * 从统一成功响应中提取refreshToken字段。
     *
     * @param result MockMvc请求结果
     * @return 刷新凭证字符串
     * @throws Exception 响应JSON解析失败
     */
    private String refresh(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("refreshToken").asText();
    }

    /**
     * 为刷新或退出场景生成包含刷新凭证的JSON请求体。
     *
     * @param refresh 待提交的刷新凭证
     * @return JSON请求体
     */
    private String tokenBody(String refresh) {
        return json.writeValueAsString(Map.of("refreshToken", refresh));
    }

    /**
     * 提交指定密码并断言统一的HTTP 401认证失败结果。
     *
     * @param password 本次测试使用的密码
     * @throws Exception MockMvc请求执行失败
     */
    private void badLogin(String password) throws Exception {
        mvc.perform(post("/api/auth/login").contentType("application/json").content(credentials(password)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40102));
    }

    /**
     * 生成固定测试用户名与指定密码组成的登录JSON，避免手工拼接字符串。
     *
     * @param password 本次请求使用的测试密码
     * @return 登录JSON请求体
     */
    private String credentials(String password) {
        return json.writeValueAsString(Map.of("username", "tenant_demo", "password", password));
    }
}
