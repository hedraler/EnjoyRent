package com.enjoyrent.transport;

import com.enjoyrent.discovery.ServiceTargets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Subscribe to explicitly configured local peers after startup. Discovery still owns every read.
 * No health dependency on upstream business data or a particular deployment order. */
@Component
@ConditionalOnProperty(name="ms.rpc.enabled",havingValue="true")
final class ReadPreparation implements AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(ReadPreparation.class);
    private final ServiceTargets targets;
    private final ReadClient client;
    private final List<String> peers;
    private Thread worker;
    private volatile boolean closed;

    ReadPreparation(ServiceTargets targets,ReadClient client,ServiceDirectory directory,
                    @Value("${ms.rpc.preconnect:}") List<String> configured) {
        this.targets=targets;
        this.client=client;
        var approved=new LinkedHashSet<String>();
        if(Set.of("dev","exercise").contains(directory.env())){
            for(String service:configured){
                if(targets.dynamic(service) && !client.preparationPaths(service).isEmpty())approved.add(service);
            }
        }
        peers=List.copyOf(approved);
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void start() {
        if(closed || worker!=null || peers.isEmpty())return;
        worker=Thread.ofPlatform().daemon(true).name("rpc-preconnect").start(this::run);
    }

    private void run() {
        var pending=new LinkedHashSet<>(peers);
        long end=System.nanoTime()+TimeUnit.MINUTES.toNanos(6);
        while(!closed && !pending.isEmpty() && System.nanoTime()<end){
            pending.removeIf(this::attempt);
            if(!pending.isEmpty() && !closed){
                try { Thread.sleep(3000); }
                catch(InterruptedException stopped){ Thread.currentThread().interrupt();return; }
            }
        }
        if(!closed && !pending.isEmpty())log.warn("rpc_preconnect_incomplete peers={}",pending);
    }

    boolean attempt(String service) {
        if(closed || !peers.contains(service))return false;
        try {
            for(String path:client.preparationPaths(service)){
                var instances=targets.instances(ServiceTargets.pool(service,path));
                if(instances.isEmpty())return false;
                // One eligible local peer per API is enough to load the codec and transport.
                // The application must still choose a current instance on every real read.
                if(closed)return false;
                client.prepare(service,instances.getFirst().getUri().resolve(path));
            }
            if(closed)return false;
            log.info("rpc_preconnect_complete peer={}",service);
            return true;
        } catch(RuntimeException error) {
            log.debug("rpc_preconnect_pending peer={} cause={}",service,error.getClass().getSimpleName());
            return false;
        }
    }

    @Override public synchronized void close(){
        closed=true;
        if(worker!=null)worker.interrupt();
    }
}
