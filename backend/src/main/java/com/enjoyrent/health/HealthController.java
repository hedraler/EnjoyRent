package com.enjoyrent.health;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用存活检查接口。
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
     * 接口响应对象。
     *
     * record 适合声明简单、不可变的数据载体。
     * Java 自动生成构造方法和字段访问方法等代码。
     */
    public record HealthResponse(
            String status,
            String application
    ) {
    }
}