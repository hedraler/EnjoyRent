package com.enjoyrent.transport;

import org.slf4j.MDC;
import java.util.UUID;

public final class Delegation {
    private Delegation() {}
    private static final ThreadLocal<Trust.Verified> CONTEXT = new ThreadLocal<>();

    public static Trust.Verified current() {
        var value = CONTEXT.get();
        if (value == null) throw new SecurityException("缺少调用身份");
        return value;
    }
    public static Trust.Identity actor() {
        var value = CONTEXT.get();
        return value == null ? Trust.Identity.visitor() : value.actor();
    }
    public static String trace() {
        String id = MDC.get("requestId");
        return id == null ? UUID.randomUUID().toString() : id;
    }
    public static void start(Trust.Verified value) {
        CONTEXT.set(value);
        MDC.put("requestId", value.trace());
    }
    public static void finish() {
        CONTEXT.remove();
        MDC.remove("requestId");
    }
}
