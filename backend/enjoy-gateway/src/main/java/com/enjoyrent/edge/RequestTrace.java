package com.enjoyrent.edge;

import java.util.UUID;
import org.slf4j.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestTrace implements WebFilter {
    private static final Logger log=LoggerFactory.getLogger(RequestTrace.class);
    @Override
    public Mono<Void> filter(ServerWebExchange ex, WebFilterChain chain) {
        long start=System.nanoTime();
        String id=UUID.randomUUID().toString();
        ex.getAttributes().put("er.id",id);
        ex.getResponse().getHeaders().set("X-Request-ID",id);
        return chain.filter(ex).doFinally(signal->{
            long total=(System.nanoTime()-start)/1000;
            long auth=ex.getAttributeOrDefault("er.authUs",0L);
            log.info("request={} upstream={} status={} sessionCalls={} authUs={} forwardUs={} totalUs={} signal={}",
                    id, ex.getAttributeOrDefault("er.target","local"),ex.getResponse().getStatusCode(),
                    ex.getAttributeOrDefault("er.sessions",0),auth,total-auth,total,signal);
        });
    }
}
