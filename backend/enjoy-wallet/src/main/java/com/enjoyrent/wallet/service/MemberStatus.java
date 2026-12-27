package com.enjoyrent.wallet.service;

import com.enjoyrent.transport.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.forbidden;

@Configuration(proxyBeanMethods=false)
@RequiredArgsConstructor
public class MemberStatus {
    private final InternalClient client;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private PublicProfileSync members;
    @Bean
    PublicProfileSync walletUsers(){
        return members=new PublicProfileSync(json,client,this::upsert);
    }
    @Scheduled(initialDelay=200,fixedDelay=12000)
    public void initial(){members.bootstrap();}

    public void requireEnabled(long id){
        if(id<=0)throw forbidden();
        var page=client.call("user","/internal/users/page",new PublicIdentity.Page(id-1,1),PublicIdentity[].class);
        if(page.length!=1 || page[0].userId()!=id)throw forbidden();
        upsert(page[0]);
        if(!page[0].enabled())throw forbidden();
    }

    private void upsert(PublicIdentity member){
        db.update((dialect.postgres() ? """
            INSERT INTO wallet_member(user_id,enabled,revision) VALUES(?,?,?)
            ON CONFLICT(user_id) DO UPDATE SET enabled=EXCLUDED.enabled, revision=EXCLUDED.revision WHERE EXCLUDED.revision>wallet_member.revision
            """ : """
            INSERT INTO wallet_member(user_id,enabled,revision) VALUES(?,?,?) AS fresh
            ON DUPLICATE KEY UPDATE enabled=IF(fresh.revision>wallet_member.revision,fresh.enabled,wallet_member.enabled),
                revision=GREATEST(wallet_member.revision,fresh.revision)
            """),member.userId(),member.enabled(),member.revision());
    }
}
