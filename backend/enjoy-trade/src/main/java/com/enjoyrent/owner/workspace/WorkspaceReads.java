package com.enjoyrent.owner.workspace;

import com.enjoyrent.transport.CallDeadline;
import com.enjoyrent.transport.Delegation;
import com.enjoyrent.transport.Trust;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Three independent blocking clients, each with a bulkhead. Only the request thread touches local SQL. */
@Component
public final class WorkspaceReads implements AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(WorkspaceReads.class);
    private final boolean parallel;
    private final Map<String,ThreadPoolExecutor> pools=new HashMap<>();
    private final long budget;
    @org.springframework.beans.factory.annotation.Autowired
    public WorkspaceReads(@Value("${ms.workspace.parallel:false}") boolean parallel){
        this(parallel,10,8,Duration.ofSeconds(4));
    }
    WorkspaceReads(boolean parallel,int workers,int queue,Duration duration){
        this.parallel=parallel;
        this.budget=duration.toNanos();
        if(parallel)for(String service:List.of("promotion","property","wallet")){
            var pool=new ThreadPoolExecutor(workers,workers,30,TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(queue),Thread.ofPlatform().name("workspace-"+service+"-",0)
                    .daemon(true).factory(),new ThreadPoolExecutor.AbortPolicy());
            pool.allowCoreThreadTimeOut(true);
            pools.put(service,pool);
        }
    }
    Batch start(){return new Batch();}

    final class Batch implements AutoCloseable {
        private final long end=Math.min(CallDeadline.end(),System.nanoTime()+budget);
        private final Trust.Verified identity=parallel?Delegation.current():null;
        private final Map<String,String> context=MDC.getCopyOfContextMap();
        private final List<FutureTask<?>> tasks=new ArrayList<>(3);
        private final CompletableFuture<Void> failure=new CompletableFuture<>();
        private final List<CompletableFuture<?>> results=new ArrayList<>(3);

        <T> Supplier<T> submit(String service,Supplier<T> action) {
            if(!parallel)return action;
            var pool=Objects.requireNonNull(pools.get(service));
            long start=System.nanoTime();
            CompletableFuture<T> result=new CompletableFuture<>();
            results.add(result);
            var task=new FutureTask<Void>(()->{
                long began=System.nanoTime();
                try(var ignored=new CallDeadline(end)) {
                    MDC.clear();
                    if(context!=null)MDC.setContextMap(context);
                    Delegation.start(identity);
                    CallDeadline.left(end);
                    result.complete(Objects.requireNonNull(action.get(),"missing required read"));
                }catch(Throwable error){
                    failure.completeExceptionally(error);
                    result.completeExceptionally(error);
                }finally{
                    log.info("request={} workspace={} queueUs={} active={} pending={}",identity.trace(),service,
                            (began-start)/1000,pool.getActiveCount(),pool.getQueue().size());
                    Delegation.finish();
                    MDC.clear();
                }
                return null;
            });
            tasks.add(task);
            try {pool.execute(task);}
            catch(RejectedExecutionException e){
                log.warn("request={} workspace={} rejected=1",identity.trace(),service);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"工作台读取繁忙");
            }
            return result::join;
        }
        void await(){
            if(!parallel)return;
            try {
                var all=CompletableFuture.allOf(results.toArray(CompletableFuture[]::new));
                CompletableFuture.anyOf(failure,all).get(CallDeadline.left(end).toNanos(),TimeUnit.NANOSECONDS);
            }catch(ExecutionException e){
                if(e.getCause() instanceof ResponseStatusException status)throw status;
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"工作台关联读取失败",e.getCause());
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"读取已取消");
            }catch(TimeoutException e){
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,"读取超过时限");
            }
        }
        boolean parallel(){return parallel;}
        public void close(){
            for(int i=0;i<tasks.size();i++){
                // A completed supplier may still be cleaning up its MDC. Do not interrupt cleanup.
                if(!results.get(i).isDone() && tasks.get(i).cancel(true))
                    for(var pool:pools.values())pool.remove(tasks.get(i));
            }
        }
    }
    @Override public void close(){pools.values().forEach(ThreadPoolExecutor::shutdownNow);}
}
