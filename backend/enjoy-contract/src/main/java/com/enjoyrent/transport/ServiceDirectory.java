package com.enjoyrent.transport;

import java.nio.file.Path;
import java.util.List;

/** 稳定的服务身份与本机端口表。生产调用必须由注册中心或显式 Agent 入口解析。 */
public record ServiceDirectory(String env, String self, Path keys) {
    public static final List<String> NAMES = List.of("gateway","user","property","promotion",
            "trade","wallet","message","search","agent");

    public ServiceDirectory {
        if (!List.of("test","dev","exercise","bench","prod").contains(env) || !NAMES.contains(self) || !keys.isAbsolute()) {
            throw new IllegalArgumentException("未设置受控的运行环境");
        }
    }

    public int port(String name) {
        int i = NAMES.indexOf(name);
        if (i < 0) throw new IllegalArgumentException("未知的服务");
        int base = switch(env) {
            case "dev" -> 24100;
            case "test" -> 24200;
            case "exercise" -> 24300;
            case "bench" -> 24400;
            default -> throw new IllegalStateException("未识别的服务环境");
        };
        return base + i;
    }

    public String http(String name) { return "http://127.0.0.1:" + port(name); }
    public String issuer(String name) { return "erms/" + env + "/" + name; }
    public String issuer() { return issuer(self); }
    public String loginIssuer() { return "erms-" + env; }
}
