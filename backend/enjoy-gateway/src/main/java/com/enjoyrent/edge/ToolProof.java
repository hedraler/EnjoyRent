package com.enjoyrent.edge;

import com.enjoyrent.rpc.v1.*;
import com.google.protobuf.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** An independent deployment secret authenticates both loopback processes.
 * The user's original short-lived delegation remains mandatory on every operation. */
final class ToolProof {
    private final SecretKeySpec key;
    private final String agent,gateway;
    private final Map<String,Long> used=new ConcurrentHashMap<>();
    private final AtomicInteger checks=new AtomicInteger();
    private static final long SKEW=10_000;

    ToolProof(String env,String secret,int port){
        if(!secret.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Missing tool identity");
        key=new SecretKeySpec(HexFormat.of().parseHex(secret),"HmacSHA256");
        agent="erms/"+env+"/agent";
        // Bind every proof to one deployment, including when two instances share a role key.
        gateway="erms/"+env+"/gateway@"+port;
    }

    private static void part(Mac mac,byte[] value){
        mac.update(ByteBuffer.allocate(4).putInt(value.length).array());
        mac.update(value);
    }
    private byte[] mac(String method,ServiceProof proof,Message body){
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(key);
            part(mac,("enjoy.v1.AgentTools/"+method).getBytes(StandardCharsets.US_ASCII));
            part(mac,proof.toBuilder().clearMac().build().toByteArray());
            // Cross-language map iteration differs. Encode the IDL without the map and
            // append each sorted (int64, UTF-8) pair with unambiguous length prefixes.
            if(body instanceof ToolReply r && r.hasRecall()){
                var b=r.toBuilder();
                b.getRecallBuilder().clearKeys();
                part(mac,b.build().toByteArray());
                for(var e:new TreeMap<>(r.getRecall().getKeysMap()).entrySet()){
                    part(mac,ByteBuffer.allocate(8).putLong(e.getKey()).array());
                    part(mac,e.getValue().getBytes(StandardCharsets.UTF_8));
                }
            }else part(mac,body.toByteArray());
            return mac.doFinal();
        } catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    static void checkId(String value){
        if(!value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
            throw new SecurityException();
    }
    void validate(String method,ToolCall input){
        ServiceProof proof=input.getProof();
        long now=System.currentTimeMillis();
        checkId(input.getTrace());
        checkId(proof.getNonce());
        if(!agent.equals(proof.getIssuer()) || !gateway.equals(proof.getAudience())
                || proof.getSentAtMs()<now-SKEW || proof.getSentAtMs()>now+SKEW
                || !MessageDigest.isEqual(proof.getMac().toByteArray(),
                    mac(method,proof,input.toBuilder().clearProof().build())))throw new SecurityException();
        if((checks.incrementAndGet()&127)==0 || used.size()>=8192)
            used.values().removeIf(exp->exp<now);
        if(used.size()>=8192 || used.putIfAbsent(proof.getNonce(),proof.getSentAtMs()+SKEW)!=null)
            throw new SecurityException();
    }
    ServiceProof response(String method,String nonce,Message value){
        checkId(nonce);
        var proof=ServiceProof.newBuilder().setIssuer(gateway).setAudience(agent).setNonce(nonce)
                .setSentAtMs(System.currentTimeMillis()).build();
        return proof.toBuilder().setMac(ByteString.copyFrom(mac(method,proof,value))).build();
    }
}
