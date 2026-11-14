package com.enjoyrent.infrastructure.file.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.infrastructure.file.dto.FileResponse;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.FileService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;

/**
 * 文件模块的HTTP控制器，提供图片上传、文件元数据查询和内容读取接口。
 * 负责接收请求参数、从已验证的JWT认证对象构造操作身份，并调用FileService完成文件业务。
 * 按结果返回统一JSON或文件资源，设置缓存、内容类型和下载方式等响应头。
 */
@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
public class FileController {
    private final FileService service;

    /** 接收一个图片和明确用途，以当前账号作为上传者，成功返回201。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<FileResponse>> upload(@RequestParam("file") MultipartFile file,
            @RequestParam("purpose") FilePurpose purpose, Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.upload(file, purpose, actor(authentication))));
    }

    /** 返回经归属校验的文件元数据，不返回内部存储键。 */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<FileResponse>> info(@PathVariable Long id, Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.info(id, actor(authentication))));
    }

    /** 根据文件分类授权后输出内容，设置nosniff、禁止缓存及安全的文件名响应头。 */
    @GetMapping("/{id}/content")
    public ResponseEntity<Resource> content(@PathVariable Long id, Authentication authentication) {
        var download = service.content(id, actor(authentication));
        var disposition = download.publiclyReadable() ? ContentDisposition.inline() : ContentDisposition.attachment();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(download.filename(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(download.mediaType())).contentLength(download.size())
                .body(download.resource());
    }

    /** 仅从Security验证后的JWT认证对象提取用户与角色，匿名请求返回空身份。 */
    private FileActor actor(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt) || !authentication.isAuthenticated()) return null;
        boolean admin = authentication.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_ADMIN"));
        return new FileActor(Long.parseLong(jwt.getToken().getSubject()), admin);
    }
}
