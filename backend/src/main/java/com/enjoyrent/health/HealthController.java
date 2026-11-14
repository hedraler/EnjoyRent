package com.enjoyrent.health;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用存活检查控制器，提供公开的HTTP健康检查接口。
 * 负责返回固定的存活状态和应用名称，用于确认请求能够到达应用；不检查MySQL、Redis等依赖的健康状态。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    /**
     * 最终请求路径：GET /api/health
     */
    @GetMapping("/health")
    public HealthResponse health() {
        // 返回对象，由 Spring MVC 将其序列化为 JSON。
        return new HealthResponse("UP", "enjoy-rent-backend");
    }

    /**
     * 应用存活检查的响应数据，承载状态标识和应用名称。
     * 由HealthController返回给Spring MVC，序列化为健康检查接口的JSON正文。
     */
    public record HealthResponse(
            String status,
            String application
    ) {
    }
}