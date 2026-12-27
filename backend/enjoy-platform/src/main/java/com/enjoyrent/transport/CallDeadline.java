package com.enjoyrent.transport;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A fan-out inherits the caller's absolute monotonic deadline, including time in queue. */
public final class CallDeadline implements AutoCloseable {
    private static final ThreadLocal<Long> END=new ThreadLocal<>();
    private final Long previous=END.get();
    public CallDeadline(long limit){ END.set(previous==null?limit:Math.min(limit,previous)); }
    public static long end(){
        Long value=END.get();
        return value==null?System.nanoTime()+TimeUnit.SECONDS.toNanos(4):value;
    }
    public static Duration left(long deadline){
        long nanos=deadline-System.nanoTime();
        if(nanos<=0)throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,"关联读取超过时限");
        return Duration.ofNanos(nanos);
    }
    @Override public void close(){if(previous==null)END.remove();else END.set(previous);}
}
