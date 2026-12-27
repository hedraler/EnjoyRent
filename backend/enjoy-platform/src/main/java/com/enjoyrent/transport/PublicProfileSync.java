package com.enjoyrent.transport;

import com.enjoyrent.infrastructure.messaging.*;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/** 仅负责公开契约、分页和版本校验。写入由各服务提供。 */
@RequiredArgsConstructor
@Slf4j
public class PublicProfileSync implements FactHandler {
    private final ObjectMapper json;
    private final InternalClient client;
    private final Consumer<PublicIdentity> sink;
    private volatile boolean initialized;
    public boolean accepts(String source,String type) {
        return source.equals("user") && type.equals("ProfileChanged");
    }
    public void apply(DomainOutbox.Fact fact){
        var card=json.treeToValue(fact.payload(),PublicIdentity.class);
        if(card.userId()!=fact.id() || card.revision()!=fact.version()) throw new IllegalArgumentException();
        sink.accept(card);
    }

    public void bootstrap() {
        if(initialized)return;
        long cursor=0;
        try {
            for(;;) {
                var page=client.call("user","/internal/users/page",new PublicIdentity.Page(cursor,250),PublicIdentity[].class);
                for (var u:page){
                    sink.accept(u);
                    cursor=u.userId();
                }
                if(page.length<250)break;
            }
            initialized=true;
            log.info("Public account projection caught up through {}",cursor);
        } catch(RuntimeException failure) {
            log.warn("Public profile backfill pending: {}",failure.getClass().getSimpleName());
        }
    }

}
