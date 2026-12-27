package com.enjoyrent.transport;

import com.enjoyrent.rpc.TripleServer;
import com.enjoyrent.rpc.Wire;
import com.enjoyrent.rpc.v1.*;
import com.github.benmanes.caffeine.cache.*;
import com.google.protobuf.Message;
import org.apache.dubbo.rpc.TriRpcStatus;
import org.slf4j.*;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;

/** Resolve signed oneof cases to a fixed set of Spring proxies once. No URL dispatch from the wire. */
@Component
@ConditionalOnProperty(name="ms.rpc.enabled",havingValue="true")
public final class ReadServer implements SmartInitializingSingleton, AutoCloseable {
    private final ServiceDirectory directory;
    private final Trust trust;
    private final RequestMappingHandlerMapping mappings;
    private final Wire wire;
    private final int port;
    private final Map<String,HandlerMethod> reads=new HashMap<>();
    private final Cache<String,Boolean> used=Caffeine.newBuilder().maximumSize(50000)
            .expireAfterWrite(Duration.ofSeconds(24)).build();
    private static final Logger log=LoggerFactory.getLogger(ReadServer.class);
    private TripleServer server;

    public ReadServer(ServiceDirectory directory, Trust trust, ObjectMapper mapper,
                      @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings,
                      @Value("${server.port}") int port) {
        this.directory=directory;
        this.trust=trust;
        this.wire=new Wire(mapper);
        this.mappings=mappings;
        this.port=port;
    }

    @Override public void afterSingletonsInstantiated() {
        String self=directory.self();
        mappings.getHandlerMethods().forEach((info,method)->{
            for(String path:info.getPatternValues()) {
                var route=ReadRoutes.ALL.get(path);
                if(route==null || !route.providers().contains(self)) continue;
                if(!info.getMethodsCondition().getMethods().equals(Set.of(RequestMethod.POST)))
                    throw new IllegalStateException("Unexpected HTTP mapping "+path);
                for(var p:method.getMethod().getParameters())
                    if(p.getType()!=Authentication.class && !p.isAnnotationPresent(RequestBody.class))
                        throw new IllegalStateException("Unsupported binding "+path);
                if(reads.putIfAbsent(path,method.createWithResolvedBean())!=null)
                    throw new IllegalStateException("Duplicate operation "+path);
            }
        });
        for(var r:ReadRoutes.ALL.values())
            if(r.providers().contains(self) && !reads.containsKey(r.path()))
                throw new IllegalStateException("Missing RPC binding "+self+" "+r.path());

        server=new TripleServer(directory,port);
        server.expose(BusinessReads.class,new Reads());
        switch(self) {
            case "wallet" -> server.expose(OwnerWallet.class,new Wallet());
            case "property" -> server.expose(OwnerProperty.class,new Property());
            case "promotion" -> server.expose(OwnerPromotion.class,new Promotion());
            default -> {}
        }
        server.start();
        log.info("rpc_ready provider={} operations={} port={}",self,reads.size(),TripleServer.port(directory.env(),port));
    }

    public final class Wallet extends DubboOwnerWalletTriple.OwnerWalletImplBase {
        @Override public Budget readBudget(OwnerRead r) {
            return (Budget)owner(r,"budget",Budget.newBuilder());
        }
    }
    public final class Property extends DubboOwnerPropertyTriple.OwnerPropertyImplBase {
        @Override public Homes readHomes(OwnerRead r) {
            return (Homes)owner(r,"homes",Homes.newBuilder());
        }
    }
    public final class Promotion extends DubboOwnerPromotionTriple.OwnerPromotionImplBase {
        @Override public Offers readOffers(OwnerRead r) {
            return (Offers)owner(r,"offers",Offers.newBuilder());
        }
    }
    public final class Reads extends DubboBusinessReadsTriple.BusinessReadsImplBase {
        @Override public BusinessReply query(BusinessQuery r){
            var b=BusinessReply.newBuilder();
            try {
                int tag=r.getInputCase().getNumber();
                var route=ReadRoutes.lookup(tag);
                var input=(Message)r.getField(BusinessQuery.getDescriptor().findFieldByNumber(tag));
                Object value=invoke(route,r.getDelegation(),input);
                wire.set(b,tag,value);
                return b.setStatus(200).build();
            } catch(ResponseStatusException e){
                int status=e.getStatusCode().value();
                return b.setStatus(status).setMessage(status>=500?"关联服务暂不可用":
                        Objects.toString(e.getReason(),"业务条件已变更")).build();
            } catch(SecurityException e){
                return b.setStatus(401).setMessage("请求来源无效").build();
            } catch(RuntimeException e){
                log.warn("rpc_failed method={} cause={}",r.getInputCase(),e.getClass().getSimpleName());
                return b.setStatus(503).build();
            }
        }
    }

    private Message owner(OwnerRead r,String name,Message.Builder b){
        var route=ReadRoutes.ALL.get("/internal/workspace/"+name);
        try {
            return wire.encode(b,invoke(route,r.getDelegation(),null));
        } catch(SecurityException e) {
            throw TriRpcStatus.fromCode(16).withDescription("denied").asException();
        } catch(ResponseStatusException e){
            throw TriRpcStatus.fromCode(e.getStatusCode().value()==403?7:14).withDescription("unavailable").asException();
        } catch(RuntimeException e){
            log.warn("rpc_failed method={} cause={}",name,e.getClass().getSimpleName());
            throw TriRpcStatus.fromCode(14).withDescription("unavailable").asException();
        }
    }

    private Object invoke(ReadRoutes.Route route,String token,Message body){
        TripleServer.active();
        long start=System.nanoTime();
        var v=trust.receive(token,ReadRoutes.scope(route,body));
        // Never evict an unexpired nonce to admit a new one at saturation.
        if(used.estimatedSize()>=49_900){
            used.cleanUp();
            if(used.estimatedSize()>=49_900)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if(!route.permits(v.source(),directory.self()) || !reads.containsKey(route.path())
                || used.asMap().putIfAbsent(v.nonce(),true)!=null)throw new SecurityException();
        var actor=v.actor();
        if(route.tag()==0 && (actor.id()<=0 || !actor.roles().contains("OWNER")))throw new SecurityException();
        try {
            Delegation.start(v);
            Authentication auth=null;
            if(actor.id()>0){
                var jwt=Jwt.withTokenValue("internal").header("alg","RS256").subject(Long.toString(actor.id()))
                        .claim("sid",actor.sid()).claim("username",actor.username()).expiresAt(actor.expiry()).build();
                var roles=actor.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList();
                auth=new JwtAuthenticationToken(jwt,roles);
                SecurityContextHolder.getContext().setAuthentication(auth);
            }
            HandlerMethod handler=reads.get(route.path());
            Method method=handler.getMethod();
            Object[] args=new Object[method.getParameterCount()];
            for(int i=0;i<args.length;i++){
                Class<?> type=method.getParameterTypes()[i];
                args[i]=type==Authentication.class?auth:wire.decode(Objects.requireNonNull(body),type);
            }
            TripleServer.active();
            Object result=method.invoke(handler.getBean(),args);
            TripleServer.active();
            return result;
        } catch(InvocationTargetException e){
            if(e.getCause() instanceof RuntimeException failure)throw failure;
            throw new IllegalStateException(e.getCause());
        } catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
        finally {
            log.info("request={} source={} triple={} elapsedUs={}",v.trace(),v.source(),route.path(),(System.nanoTime()-start)/1000);
            SecurityContextHolder.clearContext();
            Delegation.finish();
        }
    }
    @Override public void close(){if(server!=null)server.close();}
}
