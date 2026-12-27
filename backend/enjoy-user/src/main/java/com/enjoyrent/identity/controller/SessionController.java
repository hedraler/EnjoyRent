package com.enjoyrent.identity.controller;

import com.enjoyrent.transport.Delegation;
import com.enjoyrent.identity.dto.CurrentUserResponse;
import com.enjoyrent.identity.exception.AuthException;
import com.enjoyrent.identity.service.LoginSessionStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
public class SessionController {
    private final LoginSessionStore sessions;
    private final JdbcClient db;

    @PostMapping("/internal/session")
    public CurrentUserResponse session() {
        var a=Delegation.current().actor();
        long started=System.nanoTime();
        if (a.id()<=0 || !sessions.active(a.sid(),a.id())) throw invalid();
        long redis=System.nanoTime();
        var rows=db.sql("""
                SELECT u.username,r.role FROM app_user u
                JOIN user_role r ON u.id=r.user_id
                WHERE u.id=? AND u.enabled=TRUE ORDER BY r.role
                """).param(a.id()).query((r,n)->new String[]{r.getString(1),r.getString(2)}).list();
        if(rows.isEmpty()) throw invalid();
        log.info("session redisCalls=1 sqlCalls=1 redisUs={} mysqlUs={}",(redis-started)/1000,(System.nanoTime()-redis)/1000);
        return new CurrentUserResponse(a.id(),rows.getFirst()[0],rows.stream().map(r->r[1]).toList());
    }
    private AuthException invalid(){ return new AuthException(40103,"登录已失效，请重新登录"); }
}
