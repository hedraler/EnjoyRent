package com.enjoyrent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 享租客后端应用的启动类，作为Spring Boot的主入口和默认组件扫描起点。
 * 负责通过SpringApplication创建应用上下文、装配组件并启动内嵌HTTP服务器。
 */
@SpringBootApplication
public class EnjoyRentApplication {

    /**
     * 创建Spring容器并启动享租客HTTP后端；由开发者或部署入口显式运行。
     *
     * @param args Spring Boot启动参数，例如环境配置与端口覆盖参数
     */
    public static void main(String[] args) {
        // 创建 Spring 容器，加载配置，并启动内嵌 Web 服务器。
        SpringApplication.run(EnjoyRentApplication.class, args);
    }
}