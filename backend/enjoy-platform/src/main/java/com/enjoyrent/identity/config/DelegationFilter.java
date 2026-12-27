package com.enjoyrent.identity.config;

import com.enjoyrent.common.api.SecurityResponseWriter;
import com.enjoyrent.transport.*;
import com.github.benmanes.caffeine.cache.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Duration;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/** 每个入口都要有独立签名。限时保存已用 jti，不缓存登录或角色。 */
final class DelegationFilter extends OncePerRequestFilter {
    private final Trust trust;
    private final SecurityResponseWriter writer;
    private final Cache<String,Boolean> used = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(24)).maximumSize(50000).build();
    DelegationFilter(Trust trust, SecurityResponseWriter writer) {
        this.trust=trust;
        this.writer=writer;
    }
    @Override
    protected boolean shouldNotFilter(HttpServletRequest r) {
        return r.getMethod().equals("GET") && r.getRequestURI().matches("/actuator/health(/infra|/readiness)?");
    }
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException,ServletException {
        Trust.Verified verified;
        try {
            String path=req.getRequestURI();
            verified=trust.receive(req.getHeader("X-Er-Delegation"), req.getMethod()+" "+path);
            if (path.startsWith("/internal/")) {
                if (path.equals("/internal/session") && !java.util.Set.of("gateway","message").contains(verified.source())) {
                    throw new SecurityException();
                }
            } else if (!"gateway".equals(verified.source())) throw new SecurityException();
            if (used.asMap().putIfAbsent(verified.nonce(),true)!=null) throw new SecurityException();
        } catch(SecurityException ex) {
            writer.error(res,401,40101,"请求来源无效");
            return;
        }
        try {
            Delegation.start(verified);
            var actor=verified.actor();
            if (actor.id()>0) {
                Jwt jwt=Jwt.withTokenValue("internal").header("alg","RS256")
                        .subject(Long.toString(actor.id())).claim("sid",actor.sid())
                        .claim("username", actor.username()).expiresAt(actor.expiry()).build();
                var authorities=actor.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList();
                SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,authorities));
            }
            chain.doFilter(req,res);
        } finally {
            Delegation.finish();
            SecurityContextHolder.clearContext();
        }
    }
}
