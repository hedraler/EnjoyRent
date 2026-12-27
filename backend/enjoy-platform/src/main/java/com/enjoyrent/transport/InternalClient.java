package com.enjoyrent.transport;

import com.enjoyrent.discovery.ServiceTargets;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.slf4j.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** 仅调用受信服务，按逻辑名签发委托。无重定向，写操作超时由业务键查证。 */
@Component
public final class InternalClient {
    private final ServiceTargets targets;
    private final LoadBalancerClient balancer;
    private final Trust trust;
    private final ObjectMapper mapper;
    private ReadClient triple;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void configureTriple(ReadClient triple){ this.triple=triple; }
    private static final Logger log=LoggerFactory.getLogger(InternalClient.class);
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build();
    public InternalClient(ServiceTargets targets, LoadBalancerClient balancer, Trust trust, ObjectMapper mapper){
        this.targets=targets;
        this.balancer=balancer;
        this.trust=trust;
        this.mapper=mapper;
    }
    URI endpoint(String service,String path) {
        if (!path.matches("/internal/[A-Za-z0-9/_-]+") || "agent".equals(service)) throw new IllegalArgumentException();
        if (!targets.dynamic(service)) return URI.create(targets.route(service,path)+path);
        String name=ServiceTargets.pool(service,path);
        try {
            var instance=balancer.choose(name);
            if (instance!=null && name.equals(instance.getServiceId()) && targets.allowed(instance))
                return instance.getUri().resolve(path);
        } catch (RuntimeException failure) {
            log.warn("discovery_failed service={} cause={}",name,failure.getClass().getSimpleName());
        }
        throw unavailable();
    }
    public static void require(String... services) {
        if(!List.of(services).contains(Delegation.current().source()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"不允许的服务调用");
    }
    public <T> T call(String service,String path,Object request,Class<T> reply) {
        return call(service,path,request,reply,Delegation.actor());
    }
    public <T> T call(String service,String path,Object request,Class<T> reply,Trust.Identity actor) {
        long start=System.nanoTime();
        String trace=Delegation.trace();
        int status=0;
        boolean rpc=triple!=null && triple.handles(service,path);
        try {
            long end=CallDeadline.end();
            URI url=endpoint(service,path);
            if(rpc) {
                T result=triple.read(service,url,request,reply,actor,trace,end);
                status=200;
                return result;
            }
            String seal=trust.sign(service,"POST "+path,actor,trace,"local");
            var req=HttpRequest.newBuilder(url)
                    .header("Content-Type","application/json").header("X-Er-Delegation",seal)
                    .timeout(CallDeadline.left(end))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(request))).build();
            var res=http.send(req,HttpResponse.BodyHandlers.ofByteArray());
            status=res.statusCode();
            if(status>=400 && status<500) {
                String detail="业务条件已变更，请重新核对";
                try { detail=mapper.readTree(res.body()).path("message").asString(detail); }
                catch(RuntimeException ignored) {}
                throw new ResponseStatusException(HttpStatus.valueOf(status),detail);
            }
            if (status<200 || status>=300) throw new IOException();
            return reply==Void.class?null:mapper.readValue(res.body(),reply);
        } catch(ResponseStatusException ex) {
            status=ex.getStatusCode().value();
            throw ex;
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch(IOException ex) { throw unavailable(); }
        finally {
            log.info("request={} target={} rpc={} status={} elapsedUs={} protocol={}",trace,service,path,status,
                    (System.nanoTime()-start)/1000,rpc?"triple":"http");
        }
    }
    private ResponseStatusException unavailable(){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"关联服务暂不可用，请稍后重试");
    }
}
