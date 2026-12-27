package com.enjoyrent.admin;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.Delegation;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import static com.enjoyrent.common.business.BusinessRules.forbidden;

/**
 * 管理员概览与审计首批查询共用有界的只读执行器，避免各服务的等待时间逐个累加。
 * 只转交已经验签的委托与追踪编号，本地数据库访问仍留在原线程，不共享事务或会话缓存。
 */
@Component
final class AdminReads implements AutoCloseable {
    private final ThreadPoolExecutor workers;
    private final long timeoutNanos;

    /** 两个管理接口共享并发上限和单次收集期限，避免每个来源重新获得完整等待时间。 */
    AdminReads() {
        this(12, 24, Duration.ofSeconds(5));
    }

    /** 空闲时释放工作线程，拒绝策略沿用线程池默认值，避免超限时在请求线程额外发起远程调用。 */
    AdminReads(int threads, int capacity, Duration timeout) {
        timeoutNanos = timeout.toNanos();
        workers = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity), Thread.ofPlatform().daemon().name("admin-read-", 0).factory());
        workers.allowCoreThreadTimeOut(true);
    }

    /** 并行读取指定服务与本地用户库。只返回全部成功的结果，超时、饱和或失败时取消其余任务。 */
    <T> Map<String, T> collect(BusinessActor actor, List<String> targets, Function<String, T> read) {
        actor.require("ADMIN");
        var auth = Delegation.current();
        if (auth.actor().id() != actor.userId() || !auth.actor().roles().contains("ADMIN")) {
            throw forbidden();
        }
        var ready = new ExecutorCompletionService<Map.Entry<String, T>>(workers);
        var tasks = new java.util.ArrayList<Future<?>>(targets.size());
        var answers = new HashMap<String, T>();
        long deadline = System.nanoTime() + timeoutNanos;
        try {
            for (String target : targets) {
                tasks.add(ready.submit(() -> {
                    try {
                        if (deadline - System.nanoTime() <= 0) {
                            throw unavailable();
                        }
                        Delegation.start(auth);
                        return Map.entry(target, read.apply(target));
                    } finally {
                        Delegation.finish();
                    }
                }));
            }
            answers.put("user", read.apply("user"));
            for (int i = 0; i < targets.size(); i++) {
                long remaining = deadline - System.nanoTime();
                var completed = remaining > 0 ? ready.poll(remaining, TimeUnit.NANOSECONDS) : null;
                if (completed == null) {
                    throw new TimeoutException();
                }
                var entry = completed.get();
                answers.put(entry.getKey(), entry.getValue());
            }
            return answers;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof ResponseStatusException business) {
                throw business;
            }
            throw unavailable();
        } catch (RejectedExecutionException | TimeoutException failure) {
            throw unavailable();
        } finally {
            tasks.forEach(task -> task.cancel(true));
        }
    }

    /** 未确认的统计或流水不能替换为零或空列表。 */
    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "管理数据暂时无法完整读取，请稍后重试");
    }

    /** 应用停止时释放执行器和等待中的读取。 */
    @Override
    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }
}
