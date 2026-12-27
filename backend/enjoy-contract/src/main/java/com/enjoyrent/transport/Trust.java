package com.enjoyrent.transport;

import com.enjoyrent.identity.dto.CurrentUserResponse;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import java.nio.file.*;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.time.Instant;
import java.util.*;

/** 外部访问 JWT 与服务间委托分开签名，服务间委托绑定方法、路径、来源和目标。 */
public final class Trust {
    public record Identity(long id, String sid, String username, List<String> roles, Instant expiry) {
        public static Identity visitor() { return new Identity(0, "", "", List.of(), Instant.MAX); }
        public Identity verified(CurrentUserResponse user) {
            if (user == null || user.id() != id) throw new SecurityException();
            return new Identity(id,sid,user.username(),List.copyOf(user.roles()),expiry);
        }
    }
    public record Verified(String source, Identity actor, String trace, String nonce, String address) {}

    private final ServiceDirectory services;
    private final Map<String,RSAPublicKey> authorities = new HashMap<>();
    private final RSAPrivateKey signing;
    private final RSAPublicKey login;
    private final RSAPublicKey vectorWorker;

    public Trust(ServiceDirectory directory) throws Exception {
        services=directory;
        var rsa=KeyFactory.getInstance("RSA");
        signing=(RSAPrivateKey) rsa.generatePrivate(new PKCS8EncodedKeySpec(
                pem(directory.keys().resolve("jwt-private.pem"))));
        for (String name: ServiceDirectory.NAMES) {
            if (name.equals("agent")) continue;
            var key=(RSAPublicKey)rsa.generatePublic(new X509EncodedKeySpec(
                    pem(directory.keys().resolve("public").resolve(name+".pem"))));
            if (key.getModulus().bitLength() < 2048) throw new SecurityException();
            authorities.put(name, key);
        }
        if (!signing.getModulus().equals(authorities.get(directory.self()).getModulus())) {
            throw new SecurityException("签名密钥与服务身份不一致");
        }
        Path worker=directory.keys().resolve("public/vector-worker.pem");
        vectorWorker=directory.self().equals("search") && Files.isRegularFile(worker)
                ?(RSAPublicKey)rsa.generatePublic(new X509EncodedKeySpec(pem(worker))):null;
        if(vectorWorker!=null && vectorWorker.getModulus().bitLength()<2048)throw new SecurityException();
        login=(RSAPublicKey)rsa.generatePublic(new X509EncodedKeySpec(
                pem(directory.keys().resolve("public/login.pem"))));
    }

    private static byte[] pem(Path path) throws Exception {
        return Base64.getDecoder().decode(Files.readString(path)
                .replaceAll("-----[A-Z ]+-----|\\s",""));
    }

    private static JWTClaimsSet verified(String raw, RSAPublicKey key, String issuer, String target,
                                         String use, long maxAge) throws Exception {
        if (raw==null || raw.length()>6144) throw new SecurityException();
        var jwt=SignedJWT.parse(raw);
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                || !jwt.verify(new RSASSAVerifier(key))) throw new SecurityException();
        JWTClaimsSet c=jwt.getJWTClaimsSet();
        var now=Instant.now();
        if (!issuer.equals(c.getIssuer()) || !List.of(target).equals(c.getAudience())
                || !use.equals(c.getStringClaim("token_use")) || c.getJWTID()==null
                || c.getSubject()==null || c.getIssueTime()==null || c.getExpirationTime()==null
                || !c.getExpirationTime().toInstant().isAfter(now)
                || c.getIssueTime().toInstant().isAfter(now.plusSeconds(2))
                || c.getExpirationTime().toInstant().isAfter(c.getIssueTime().toInstant().plusSeconds(maxAge))
                || c.getNotBeforeTime()!=null && c.getNotBeforeTime().toInstant().isAfter(now)) {
            throw new SecurityException();
        }
        return c;
    }

    private static Identity identity(JWTClaimsSet c, boolean internal) throws Exception {
        long id=Long.parseLong(c.getSubject());
        String sid=c.getStringClaim("sid");
        if (id<0 || id==0 && !internal || id>0 && (sid==null || !UUID.fromString(sid).toString().equals(sid))) {
            throw new SecurityException();
        }
        return new Identity(id,sid,internal?c.getStringClaim("username"):"",
                internal ? List.copyOf(c.getStringListClaim("roles")) : List.of(), c.getExpirationTime().toInstant());
    }

    public Identity access(String token) {
        try {
            return identity(verified(token,login,services.loginIssuer(),
                    services.loginIssuer()+"-web","access",900), false);
        } catch(Exception ex) { throw new SecurityException("登录失效"); }
    }

    public String sign(String target, String scope, Identity actor, String requestId, String ip) {
        var now=Instant.now();
        long ttl=target.equals("agent")?90:20;
        var end=actor.expiry().isBefore(now.plusSeconds(ttl)) ? actor.expiry() : now.plusSeconds(ttl);
        if (!end.isAfter(now)) throw new SecurityException("登录已过期");
        var claims=new JWTClaimsSet.Builder().subject(String.valueOf(actor.id())).issuer(services.issuer())
                .audience(services.issuer(target)).jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now)).expirationTime(Date.from(end)).claim("token_use","delegate")
                .claim("scope",scope).claim("requestId",requestId).claim("sid",actor.sid())
                .claim("roles",actor.roles()).claim("username",actor.username()).claim("ip",ip).build();
        var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(services.self()).build(),claims);
        try {
            jwt.sign(new RSASSASigner(signing));
            return jwt.serialize();
        } catch (JOSEException ex) { throw new IllegalStateException("内部签名失败"); }
    }

    public Verified receive(String token, String scope) {
        try {
            if (token==null || token.length()>6144) throw new SecurityException();
            String source=SignedJWT.parse(token).getHeader().getKeyID();
            if ("vector-worker".equals(source)) {
                if (vectorWorker==null || !scope.matches("POST /internal/semantic/(claim|commit)"))
                    throw new SecurityException();
                var c=verified(token,vectorWorker,services.issuer("vector-worker"),services.issuer(),"vector-task",20);
                if (!"0".equals(c.getSubject()) || !scope.equals(c.getStringClaim("scope"))) throw new SecurityException();
                return new Verified(source,Identity.visitor(),UUID.fromString(c.getStringClaim("requestId")).toString(),
                        UUID.fromString(c.getJWTID()).toString(),"worker");
            }
            if (!authorities.containsKey(source)) throw new SecurityException();
            var c=verified(token,authorities.get(source),services.issuer(source),services.issuer(),
                    "delegate",20);
            if (!scope.equals(c.getStringClaim("scope"))) throw new SecurityException();
            return new Verified(source,identity(c,true),c.getStringClaim("requestId"),c.getJWTID(),c.getStringClaim("ip"));
        } catch (Exception ex) { throw new SecurityException("内部身份无效"); }
    }

    public static boolean agentQuery(String method,String path) {
        return method.equals("POST") && Set.of("/api/rent-assistant/candidates",
                "/api/rent-assistant/vector-candidates", "/api/rent-assistant/destinations/resolve",
                "/api/rent-assistant/commutes/estimate").contains(path)
                || method.equals("GET") && path.equals("/api/rent-assistant/vector-context");
    }

    /** 仅供经 Agent 接口签发的查询委托回到网关。所有回调都重新检查会话。 */
    public Identity callback(String token, String method, String path) {
        return callback(token,method,path,null);
    }

    public Identity callback(String token, String method, String path, String parent) {
        try {
            var c=verified(token,authorities.get("gateway"),services.issuer("gateway"),
                    services.issuer("agent"),"delegate",90);
            if(parent!=null && !parent.equals(c.getStringClaim("requestId")))throw new SecurityException();
            String scope=c.getStringClaim("scope");
            boolean allowed=method.equals("GET") && path.matches("/api/rent-assistant/(window|bookings/[a-fA-F0-9-]{36})")
                    || method.equals("POST") && path.matches("/api/rent-assistant/(units/check|preview)");
            if (agentQuery(method,path))
                allowed=scope.matches("POST /api/agent/v1/sessions/[a-zA-Z0-9_-]{1,128}/runs");
            if (method.equals("POST") && path.equals("/api/rent-assistant/bookings")) {
                allowed=scope.matches("POST /api/agent/v1/booking-drafts/[a-zA-Z0-9_-]+/confirm");
            }
            if (!allowed || !scope.matches("(GET|POST|PUT|DELETE) /api/agent/v1/.+")) throw new SecurityException();
            return identity(c,false);
        } catch (Exception ex) { throw new SecurityException("委托范围无效"); }
    }

    /** MQ 可能长时间积压。持久事件签名不充当登录凭证，重放由本地回执去重。 */
    public String seal(byte[] event) {
        try {
            Signature signature=Signature.getInstance("SHA256withRSA");
            signature.initSign(signing);
            signature.update(event);
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("事件签名失败"); }
    }
    public void authenticateFact(String source, byte[] event, String proof) {
        try {
            Signature signature=Signature.getInstance("SHA256withRSA");
            signature.initVerify(authorities.get(source));
            signature.update(event);
            if (!signature.verify(Base64.getDecoder().decode(proof))) throw new SecurityException();
        } catch (GeneralSecurityException | IllegalArgumentException ex) { throw new SecurityException("事件签名无效"); }
    }
}
