package com.enjoyrent.rpc;

import com.enjoyrent.transport.ServiceDirectory;
import org.apache.dubbo.config.*;
import org.apache.dubbo.config.bootstrap.DubboBootstrap;
import org.apache.dubbo.rpc.RpcContext;
import org.apache.dubbo.rpc.TriRpcStatus;
import java.util.Set;
import java.util.List;

/** IDL export only. One explicit local address family per deployment. Discovery remains owned by ServiceTargets. */
public final class TripleServer implements AutoCloseable {
    private final DubboBootstrap bootstrap;
    private final ProtocolConfig protocol;

    public static int port(String env,int http){
        if(!Set.of("dev","exercise","test","bench").contains(env) || http<24100 || http>24639)
            throw new IllegalArgumentException("Triple requires a known local deployment");
        int base=http/100;
        if(!switch(env){
            case "dev" -> base==241;
            case "test" -> base==242;
            case "bench" -> base==244;
            default -> base==243 || base==246;
        })throw new IllegalArgumentException("Cross-environment endpoint");
        return http+1000;
    }
    public TripleServer(ServiceDirectory directory,int http) {
        int port=port(directory.env(),http);
        // Dubbo's optional REST adapter assumes Spring 6. REST belongs to the existing Gateway.
        System.setProperty("dubbo.protocol.triple.rest.enabled","false");
        System.setProperty("dubbo.application.qos-enable","false");
        // ProtocolConfig.host validates DNS-style names. Pin the actual bind and
        // advertised IP explicitly, before initializing Dubbo.
        String loopback=RpcLoopback.selected().bind();
        for(String name:List.of("TRI_DUBBO_IP_TO_BIND","TRI_DUBBO_IP_TO_REGISTRY")){
            if(System.getenv(name)!=null && !loopback.equals(System.getenv(name)))
                throw new IllegalArgumentException("Non-loopback RPC override");
            if(System.getProperty(name)!=null && !loopback.equals(System.getProperty(name)))
                throw new IllegalArgumentException("Conflicting RPC address");
            System.setProperty(name,loopback);
        }
        var app=new ApplicationConfig("enjoy-"+directory.env()+"-"+directory.self()+"-"+http);
        app.setQosEnable(false);
        protocol=new ProtocolConfig("tri",port);
        protocol.setThreads(12);
        protocol.setQueues(16);
        protocol.setIothreads(2);
        protocol.setPayload(4*1024*1024);
        protocol.setThreadpool("fixed");
        bootstrap=DubboBootstrap.getInstance().application(app).registry(new RegistryConfig("N/A")).protocol(protocol);
    }
    public <T> void expose(Class<T> api,T implementation){
        var svc=new ServiceConfig<T>();
        svc.setInterface(api);
        svc.setRef(implementation);
        svc.setProtocol(protocol);
        svc.setRetries(0);
        svc.setRegister(false);
        svc.setTimeout(4000);
        bootstrap.service(svc);
    }
    public void start(){bootstrap.start();}
    public void close(){bootstrap.destroy();}
    public static void active(){
        var c=RpcContext.getCancellationContext();
        if(c!=null && c.isCancelled())throw TriRpcStatus.CANCELLED.asException();
    }
}
