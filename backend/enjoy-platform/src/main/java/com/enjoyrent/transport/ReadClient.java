package com.enjoyrent.transport;

import com.enjoyrent.rpc.TripleServer;
import com.enjoyrent.rpc.Wire;
import com.enjoyrent.rpc.v1.*;
import com.google.protobuf.Message;
import org.apache.dubbo.config.ReferenceConfig;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Discovery and trust are shared with HTTP. Each selected target gets one multiplexed reference.
 * No framework retry, speculative second transport or consumer-side URL from callers. */
@Component
@ConditionalOnProperty(name="ms.rpc.enabled",havingValue="true")
public final class ReadClient implements AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(ReadClient.class);
    record Target(Class<?> api,int port){}
    private final ConcurrentMap<Target,Channel> refs=new ConcurrentHashMap<>();
    private final AtomicBoolean closing=new AtomicBoolean();
    private final ConcurrentMap<String,Limit> limits=new ConcurrentHashMap<>();
    private final ServiceDirectory directory;
    private final Wire wire;
    private final Trust trust;
    private final Set<String> allowed;

    /** All mutations are serialized by refs.compute for this target only. A transport
     * error never destroys an in-use proxy. Only a new independent read can reconnect. */
    static final class Channel {
        final ReferenceConfig<?> ref;
        int users;
        boolean retired;
        Channel(ReferenceConfig<?> ref){this.ref=ref;}
        Channel borrow(){
            if(retired)throw unavailable("正在重新连接");
            users++;
            return this;
        }
        Channel release(boolean discard) {
            if(users<=0)throw new IllegalStateException("Unbalanced Triple lease");
            users--;
            return retire(discard);
        }
        Channel retire(boolean discard){
            retired|=discard;
            if(!retired || users>0)return this;
            try {ref.destroy();}
            catch(RuntimeException e){log.warn("rpc_retire_failed cause={}",e.getClass().getSimpleName());}
            return null;
        }
    }

    static final class Limit {
        final Semaphore slots=new Semaphore(12);
        final AtomicInteger failures=new AtomicInteger();
        volatile long openUntil;
        void failure(){
            if(failures.incrementAndGet()>=3)openUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        }
        void success(){failures.set(0);openUntil=0;}
    }

    /** Triple multiplexes multiple interfaces onto one transport. A dead
     * connection can be retained by a completely idle sibling reference.
     * Invalidate only the observed references to that endpoint. Active RPCs
     * keep their leases, and concurrent replacements cannot be discarded. */
    static void retireEndpoint(ConcurrentMap<Target,Channel> channels,Target failed) {
        channels.forEach((target,seen)->{
            if(target.port()!=failed.port())return;
            channels.computeIfPresent(target,(k,current)->current==seen?current.retire(true):current);
        });
    }

    public ReadClient(ServiceDirectory directory,Trust trust,ObjectMapper mapper,
                      @Value("${ms.rpc.reads:*}") String reads){
        this.directory=directory;
        this.trust=trust;
        this.wire=new Wire(mapper);
        this.allowed=reads.equals("*")?ReadRoutes.ALL.keySet():reads.isBlank()?Set.of():Set.of(reads.split(","));
        if(!ReadRoutes.ALL.keySet().containsAll(allowed))throw new IllegalArgumentException("Invalid read allowlist");
    }
    boolean handles(String service,String path){
        return allowed.contains(path) && ReadRoutes.ALL.get(path).permits(directory.self(),service);
    }

    private ReferenceConfig<?> build(Target target){
        var ref=new ReferenceConfig<>();
        ref.setInterface(target.api());
        ref.setInjvm(false);
        ref.setRetries(0);
        ref.setCluster("failfast");
        ref.setCheck(false);
        ref.setTimeout(4000);
        ref.setUrl("tri://"+com.enjoyrent.rpc.RpcLoopback.selected().authority()+":"+target.port());
        try {ref.get();return ref;}
        catch(RuntimeException failure){ref.destroy();throw failure;}
    }
    private static Class<?> api(String path){
        return switch(path){
            case "/internal/workspace/budget" -> OwnerWallet.class;
            case "/internal/workspace/homes" -> OwnerProperty.class;
            case "/internal/workspace/offers" -> OwnerPromotion.class;
            default -> BusinessReads.class;
        };
    }
    private CompletableFuture<? extends Message> issue(Object proxy,ReadRoutes.Route route,
                                                       String service,Object request,Trust.Identity actor,String trace) {
        if(route.tag()==0){
            if(actor.id()<=0 || !actor.roles().contains("OWNER") || !(request instanceof Number n) || n.longValue()!=actor.id())
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"房东身份无效");
            String seal=trust.sign(service,ReadRoutes.scope(route,null),actor,trace,"local");
            var body=OwnerRead.newBuilder().setDelegation(seal).build();
            return switch(proxy){
                case OwnerWallet w -> w.readBudgetAsync(body);
                case OwnerPromotion p -> p.readOffersAsync(body);
                case OwnerProperty h -> h.readHomesAsync(body);
                default -> throw new IllegalStateException();
            };
        }
        var b=BusinessQuery.newBuilder();
        wire.set(b,route.tag(),request);
        var input=(Message)b.getField(Wire.field(b,route.tag()));
        b.setDelegation(trust.sign(service,ReadRoutes.scope(route,input),actor,trace,"local"));
        return ((BusinessReads)proxy).queryAsync(b.build());
    }

    private Target target(String service,URI url) {
        String path=url.getPath();
        if(!"127.0.0.1".equals(url.getHost()) || !"http".equals(url.getScheme()) || !handles(service,path))
            throw new SecurityException("Unsafe internal target");
        return new Target(api(path),TripleServer.port(directory.env(),url.getPort()));
    }

    /** One configured, permitted route per logical pool and interface. Never a business request. */
    List<String> preparationPaths(String service) {
        record Link(String pool,Class<?> api) {}
        var links=new LinkedHashMap<Link,String>();
        for(String path:new TreeSet<>(allowed)){
            if(handles(service,path)){
                String pool=com.enjoyrent.discovery.ServiceTargets.pool(service,path);
                links.putIfAbsent(new Link(pool,api(path)),path);
            }
        }
        return List.copyOf(links.values());
    }

    /** Prepare the reference only. No delegation, actor, query, circuit state or call permit.
     * A concurrent real read may win. Never hold a map lock while preparing the idle reference. */
    void prepare(String service,URI url) {
        Target selected=target(service,url);
        prepare(refs,closing,selected,this::build);
    }

    static void prepare(ConcurrentMap<Target,Channel> refs,AtomicBoolean closing,Target selected,
                        java.util.function.Function<Target,ReferenceConfig<?>> factory) {
        if(closing.get() || refs.containsKey(selected))return;
        Channel idle=new Channel(factory.apply(selected));
        if(closing.get() || refs.putIfAbsent(selected,idle)!=null){
            idle.retire(true);
            return;
        }
        if(closing.get()){
            refs.computeIfPresent(selected,(k,v)->v==idle?v.retire(true):v);
        }
    }

    <T> T read(String service, URI url,Object request,Class<T> result,Trust.Identity actor,String trace,long deadline)
            throws InterruptedException {
        String path=url.getPath();
        var target=target(service,url);
        var route=ReadRoutes.ALL.get(path);
        Limit limit=limits.computeIfAbsent(service,k->new Limit());
        if(limit.openUntil!=0 && System.nanoTime()<limit.openUntil)throw unavailable("熔断");
        if(!limit.slots.tryAcquire())throw unavailable("读取繁忙");
        CompletableFuture<? extends Message> pending=null;
        Channel channel=null;
        boolean retire=false;
        try {
            CallDeadline.left(deadline);
            channel=refs.compute(target,(k,current)->{
                if(closing.get())throw unavailable("实例退出");
                return (current==null?new Channel(build(k)):current).borrow();
            });
            CallDeadline.left(deadline);
            pending=issue(channel.ref.get(),route,service,request,actor,trace);
            Message value=pending.get(CallDeadline.left(deadline).toNanos(),TimeUnit.NANOSECONDS);
            if(value instanceof BusinessReply reply){
                int status=reply.getStatus();
                if(status>=400 && status<500){
                    limit.success();
                    throw new ResponseStatusException(HttpStatus.valueOf(status),reply.getMessage());
                }
                if(status!=200 || reply.getOutputCase().getNumber()!=route.tag()){
                    limit.failure();
                    throw unavailable("关联服务出错");
                }
                value=(Message)reply.getField(BusinessReply.getDescriptor().findFieldByNumber(route.tag()));
            }
            T decoded=wire.decode(value,result);
            limit.success();
            return decoded;
        } catch(TimeoutException e) {
            limit.failure();
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,"读取超时");
        } catch(ResponseStatusException e) {
            throw e;
        } catch(SecurityException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"登录失效");
        } catch(ExecutionException | RuntimeException e){
            Throwable cause=e instanceof ExecutionException?e.getCause():e;
            int code=-1;
            if(cause instanceof org.apache.dubbo.rpc.StatusRpcException tri){
                code=tri.getStatus().code.code;
                if(code==16 || code==7)throw new ResponseStatusException(
                    code==16?HttpStatus.UNAUTHORIZED:HttpStatus.FORBIDDEN,"无效委托");
            }
            limit.failure();
            if(code==14 || cause instanceof org.apache.dubbo.rpc.RpcException rpc && rpc.isNetwork())
                retireEndpoint(refs,target);
            // Retire a failed connection after GOAWAY. Only a later independent read may reconnect.
            retire=e instanceof ExecutionException || e instanceof org.apache.dubbo.rpc.RpcException;
            log.warn("request={} rpc_error={} code={} method={} available={} failures={}",trace,cause.getClass().getSimpleName(),
                    code,path,limit.slots.availablePermits(),limit.failures.get());
            throw unavailable("读取失败");
        } finally {
            try {
                if(pending!=null && !pending.isDone())pending.cancel(true);
            } finally {
                limit.slots.release();
                final boolean discard=retire;
                if(channel!=null)refs.computeIfPresent(target,(k,entry)->entry.release(discard));
            }
        }
    }
    private static ResponseStatusException unavailable(String reason){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,reason+"，请稍后重试");
    }
    @Override public void close(){
        closing.set(true);
        refs.forEach((target,channel)->refs.computeIfPresent(target,(k,v)->v.retire(true)));
    }
}
