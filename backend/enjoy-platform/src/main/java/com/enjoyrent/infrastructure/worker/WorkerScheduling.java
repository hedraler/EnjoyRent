package com.enjoyrent.infrastructure.worker;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
@WorkerOnly
@EnableScheduling
class WorkerScheduling {
    @Bean
    ThreadPoolTaskScheduler taskScheduler(WorkerLease lease,
            @org.springframework.beans.factory.annotation.Value("${spring.task.scheduling.pool.size:3}") int size) {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(size);
        scheduler.setThreadNamePrefix("domain-job-");
        scheduler.setTaskDecorator(task -> () -> {
            lease.require();
            task.run();
        });
        return scheduler;
    }
}
