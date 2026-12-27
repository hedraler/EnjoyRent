package com.enjoyrent.edge;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.dto.CurrentUserResponse;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Trust.Identity;
import java.time.Duration;
import java.util.*;
import com.enjoyrent.discovery.ServiceTargets;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.gateway.route.Route;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

@Component
public final class EdgeIdentity {
    private final EdgeLimit limit;
    private final Trust trust;
    private final WebClient user;
    private final ObjectMapper mapper;

    public EdgeIdentity(Trust trust, ServiceTargets targets, EdgeLimit limit, ObjectMapper mapper,
            @Qualifier("discoverySession") WebClient.Builder discovery,
            @Qualifier("directSession") WebClient.Builder direct) {
        this.limit=limit;
        this.trust=trust;
        this.mapper=mapper;
        user=targets.dynamic("user") ? discovery.clone().baseUrl("http://enjoy-user").build()
                : direct.clone().baseUrl(targets.route("user","/internal/session")).build();
    }

    GatewayFilter forward(String service,String routePath) {
        return (ex,chain)->{
            var req=ex.getRequest();
            long start=System.nanoTime();
            String id=ex.getRequiredAttribute("er.id");
            String ip=limit.client(req.getRemoteAddress(),req.getHeaders().get("X-Forwarded-For"));
            if(ip==null)return error(ex,400,"无法识别请求来源");
            String path=req.getURI().getRawPath();
            String method=req.getMethod().name();
            ex.getAttributes().put("er.target",service);
            if(Trust.agentQuery(method,routePath) && !path.equals(routePath) || path.contains("//") || path.contains(";") || path.contains("..")
                    || path.toLowerCase(Locale.ROOT).matches(".*%(2f|5c|2e|3b|25).*")) {
                return error(ex,400,"请求路径无效");
            }
            if (!limit.allowIp(ip)) return error(ex,429,"请求过于频繁");
            return Mono.fromCallable(()->parse(req.getHeaders(),method,path)).subscribeOn(Schedulers.boundedElastic())
                    .flatMap(a->{
                        if(a.id()==0) return Mono.just(a);
                        ex.getAttributes().put("er.sessions",1);
                        return user.post().uri("/internal/session")
                                .header("X-Er-Delegation",trust.sign("user","POST /internal/session",a,id,ip))
                                .retrieve().bodyToMono(CurrentUserResponse.class)
                                .switchIfEmpty(Mono.error(new SecurityException()))
                                .timeout(Duration.ofSeconds(4)).map(a::verified);
                    }).publishOn(Schedulers.boundedElastic())
                    .flatMap(a->{
                        Route route=ex.getRequiredAttribute(GATEWAY_ROUTE_ATTR);
                        if(a.id()!=0 && !limit.allowAccount(a.id(),route.getId()))
                            return error(ex,429,"请求过于频繁");
                        if(service.equals("agent") && a.id()==0 && !path.equals("/api/agent/v1/health"))
                            return error(ex,401,"请先登录");
                        String token=trust.sign(service,method+" "+path,a,id,ip);
                        var clean=req.mutate().headers(h->{
                            for (String header:new ArrayList<>(h.headerSet().stream().map(Map.Entry::getKey).toList())) {
                                String key=header.toLowerCase(Locale.ROOT);
                                if(key.startsWith("x-") && !Set.of("x-chat-workspace","x-rent-source").contains(key) || key.equals("forwarded") || key.equals("cookie")
                                        || key.equals("authorization") || key.equals("proxy-authorization")) h.remove(header);
                            }
                            h.set("X-Er-Delegation",token);
                            h.set("X-Request-ID",id);
                        }).build();
                        ex.getAttributes().put("er.authUs",(System.nanoTime()-start)/1000);
                        return chain.filter(ex.mutate().request(clean).build());
                    })
                    .onErrorResume(err->{
                        if (ex.getResponse().isCommitted())return Mono.error(err);
                        if (err instanceof SecurityException ||
                                err instanceof WebClientResponseException.Unauthorized) return error(ex,401,"登录已失效，请重新登录");
                        return error(ex,503,"服务暂不可用，请稍后再试");
                    });
        };
    }

    private Identity parse(HttpHeaders headers,String method,String path) {
        var auth=headers.get(HttpHeaders.AUTHORIZATION);
        var callbacks=headers.get("X-Er-Agent-Callback");
        if(callbacks!=null){
            if(callbacks.size()!=1 || auth!=null || callbacks.getFirst().isBlank())
                throw new SecurityException();
            return trust.callback(callbacks.getFirst(),method,path);
        }
        if (Trust.agentQuery(method,path))throw new SecurityException();
        if (path.startsWith("/api/auth/") || path.equals("/ws/conversations"))return Identity.visitor();
        if (auth==null) return Identity.visitor();
        if (auth.size()!=1 || !auth.getFirst().startsWith("Bearer "))throw new SecurityException();
        return trust.access(auth.getFirst().substring(7));
    }

    private Mono<Void> error(ServerWebExchange exchange,int status,String message) {
        var res=exchange.getResponse();
        res.setStatusCode(HttpStatus.valueOf(status));
        res.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if(status==401) res.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,"Bearer");
        return res.writeWith(Mono.just(res.bufferFactory().wrap(
                mapper.writeValueAsBytes(ApiResponse.failure(status*100+1,message)))));
    }
}
