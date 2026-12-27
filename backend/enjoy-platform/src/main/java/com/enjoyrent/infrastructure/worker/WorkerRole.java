package com.enjoyrent.infrastructure.worker;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

public final class WorkerRole implements Condition {
    @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return enabled(context.getEnvironment());
    }

    public static boolean enabled(Environment env) {
        String role = env.getProperty("ms.search.role","writer");
        boolean jobs = env.getProperty("ms.jobs.enabled",Boolean.class,true);
        if (!"writer".equals(role) && !("reader".equals(role) && "search".equals(env.getProperty("ms.service"))))
            throw new IllegalArgumentException("Invalid search instance role");
        if ("search".equals(env.getProperty("ms.service")) && "writer".equals(role) && !jobs)
            throw new IllegalArgumentException("A search writer must also own the index worker");
        return jobs && "writer".equals(role);
    }
}
