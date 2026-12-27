package com.enjoyrent.infrastructure.worker;

import java.lang.annotation.*;
import org.springframework.context.annotation.*;

@Target({ElementType.TYPE,ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Conditional(WorkerRole.class)
@DependsOn("workerLease")
public @interface WorkerOnly {}
