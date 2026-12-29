package com.enjoyrent.edge;

import com.enjoyrent.rpc.*;
import com.enjoyrent.rpc.v1.*;
import com.enjoyrent.transport.ServiceDirectory;
import com.enjoyrent.transport.Trust;
import io.netty.channel.ChannelOption;
import org.apache.dubbo.rpc.RpcContext;
import org.apache.dubbo.rpc.TriRpcStatus;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.http.*;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Controlled gRPC facade. WebClient connects only to the current local Gateway so the very same
 * Sentinel route, EdgeIdentity, online session lookup, ACLs and controller validation still run.
 * There is exactly one dispatch, including when the client loses its response to a submission. */
@Component
@ConditionalOnProperty(name="ms.rpc.tools.enabled",havingValue="true")
public final class ToolGateway extends DubboAgentToolsTriple.AgentToolsImplBase implements AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(ToolGateway.class);
    private static final String BASE="/api/rent-assistant/";
    private final ConnectionProvider pool=ConnectionProvider.builder("tool-gateway")
            .maxConnections(12).pendingAcquireMaxCount(12).maxIdleTime(Duration.ofSeconds(15))
            .pendingAcquireTimeout(Duration.ofMillis(250)).build();
    private final Semaphore slots=new Semaphore(12);
    private final ToolProof proofs;
    private final Trust trust;
    private final TripleServer server;
    private final WebClient client;
    private final ToolCodec codec;
    private final HttpClient local;
    private final ObjectMapper mapper;
    private final AtomicBoolean accepting=new AtomicBoolean();
    private final int port;

    public ToolGateway(ServiceDirectory directory,Trust trust,ObjectMapper mapper,
                       @Value("${server.port}") int port,@Value("${er.tool.key}") String key){
        if(!directory.self().equals("gateway") || !(port%100==0 || directory.env().equals("exercise") && port==24610))
            throw new IllegalArgumentException("Gateway only");
        this.port=port;
        this.mapper=mapper;
        this.codec=new ToolCodec(mapper);
        this.trust=trust;
        proofs=new ToolProof(directory.env(),key,TripleServer.port(directory.env(),port));
        server=new TripleServer(directory,port);
        local=HttpClient.create(pool).option(ChannelOption.CONNECT_TIMEOUT_MILLIS,500)
                .followRedirect(false).disableRetry(true).responseTimeout(Duration.ofSeconds(5));
        client=WebClient.builder().baseUrl("http://127.0.0.1:"+port)
                .codecs(c->c.defaultCodecs().maxInMemorySize(4*1024*1024))
                .clientConnector(new ReactorClientHttpConnector(local)).build();
    }
    @EventListener(ApplicationReadyEvent.class)
    public void start(){
        // Load codecs and Netty's local resources before advertising Ready. No tenant or I/O.
        codec.checkSearch();
        local.warmup().block(Duration.ofSeconds(10));
        log.info("rpc_tool_codec_ready operations=CONTEXT,RECALL,CHECK");
        server.expose(AgentTools.class,this);
        server.start();
        accepting.set(true);
        log.info("rpc_ready provider=gateway operations=10 port={}",port+1000);
    }
    @Override public void close(){ accepting.set(false);server.close();pool.dispose(); }
    @Override public Readiness ready(Challenge input) {
        if(!accepting.get())throw TriRpcStatus.UNAVAILABLE.asException();
        try {
            return Readiness.newBuilder().setProof(proofs.response("Ready",input.getNonce(),input)).build();
        }catch(SecurityException denied){throw TriRpcStatus.fromCode(16).asException();}
    }
    @Override public ToolReply read(ToolCall input){return handle(input,false);}
    @Override public ToolReply submit(ToolCall input){return handle(input,true);}

    static String route(ToolCall input,boolean write){
        if(write!=input.hasConfirm())throw new SecurityException();
        return BASE+switch(input.getInputCase()){
            case CANDIDATES -> "candidates";
            case CONTEXT -> "vector-context";
            case RECALL -> "vector-candidates";
            case CHECK -> "units/check";
            case RESOLVE -> "destinations/resolve";
            case ESTIMATE -> "commutes/estimate";
            case WINDOW -> "window";
            case PREVIEW -> "preview";
            case CONFIRM -> {
                if(!input.getConfirm().getConfirmed() || !input.getConfirm().hasSelection())throw new SecurityException();
                ToolProof.checkId(input.getConfirm().getRequestId());
                yield "bookings";
            }
            case LOOKUP -> {
                String id=input.getLookup().getRequestId();
                ToolProof.checkId(id);
                yield "bookings/"+id;
            }
            default -> throw new SecurityException();
        };
    }
    private ToolReply handle(ToolCall input,boolean write){
        final String rpc=write?"Submit":"Read";
        if(!accepting.get())throw TriRpcStatus.UNAVAILABLE.asException();
        if(!slots.tryAcquire())throw TriRpcStatus.fromCode(8).asException();
        long start=System.nanoTime();
        try {
            proofs.validate(rpc,input);
            String path=route(input,write);
            boolean get=input.hasWindow() || input.hasLookup() || input.hasContext();
            trust.callback(input.getCallback(),get?"GET":"POST",path,input.getTrace());
            TripleServer.active();
            int tag=input.getInputCase().getNumber();
            var call=client.method(get?HttpMethod.GET:HttpMethod.POST).uri(path)
                    .header("X-Er-Agent-Callback",input.getCallback());
            if(!get){
                call.contentType(MediaType.APPLICATION_JSON).bodyValue(codec.body(input));
            }
            var future=call.exchangeToMono(r->r.toEntity(byte[].class)).timeout(Duration.ofMillis(5500)).toFuture();
            var cancel=RpcContext.getCancellationContext();
            if(cancel!=null)cancel.addListener(ctx->future.cancel(true));
            ResponseEntity<byte[]> r;
            try{r=future.get(5600,TimeUnit.MILLISECONDS);}
            finally{if(!future.isDone())future.cancel(true);}
            TripleServer.active();
            String id=Objects.requireNonNull(r.getHeaders().getFirst("X-Request-ID"));
            ToolProof.checkId(id);
            int status=r.getStatusCode().value();
            var reply=ToolReply.newBuilder().setStatus(status).setTrace(id);
            if(status==200 || status==400 || status==409 || status==422){
                var envelope=mapper.readTree(r.getBody());
                if(status==200){
                    if(envelope.path("code").asInt(-1)!=0)throw new IllegalStateException("Invalid envelope");
                    var data=envelope.path("data");
                    if(input.hasLookup() && (data.isNull() || data.isMissingNode()))reply.setAbsent(true);
                    else {
                        if(data.isNull() || data.isMissingNode())throw new IllegalStateException("Missing result");
                        codec.populate(reply,tag,data);
                    }
                }else reply.setMessage(envelope.path("message").asString("请重新核对条件。"));
            }
            log.info("request={} child={} tool={} status={} elapsedUs={} available={}",input.getTrace(),id,
                    input.getInputCase(),status,(System.nanoTime()-start)/1000,slots.availablePermits());
            return reply.setProof(proofs.response(rpc,input.getProof().getNonce(),reply.build())).build();
        }catch(SecurityException denied){
            throw TriRpcStatus.fromCode(16).withDescription("denied").asException();
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw TriRpcStatus.CANCELLED.asException();
        }catch(Exception failure){
            log.warn("tool_failure={} type={}",input.getInputCase(),failure.getClass().getSimpleName());
            throw TriRpcStatus.UNAVAILABLE.withDescription("tool unavailable").asException();
        }finally{slots.release();}
    }
}
