package com.enjoyrent.identity.mail;

import com.enjoyrent.identity.dto.RegisterRequest;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RegistrationCodes {
    public record Issued(String batchId,int expiresIn,int resendIn) {}
    private static final String PURPOSE="REGISTER";
    private final SecureRandom random=new SecureRandom();
    private final JdbcTemplate db;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final TransactionTemplate tx;
    private final RegistrationMail mail;
    private final byte[] secret;
    public RegistrationCodes(com.enjoyrent.common.business.DatabaseDialect dialect, JdbcTemplate db, TransactionTemplate tx, RegistrationMail mail,
                             @Value("${REGISTRATION_CODE_KEY:}") String key) {
        this.dialect=dialect;
        this.db=db;
        this.tx=tx;
        this.mail=mail;
        this.secret=key.getBytes(StandardCharsets.UTF_8);
    }
    private byte[] digest(String... parts) {
        if(secret.length<32) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"尚未配置验证码保护密钥");
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return mac.doFinal(String.join("\0",parts).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("验证码保护不可用"); }
    }
    private String normalize(String value) {
        String email=value==null?"":value.strip().toLowerCase(Locale.ROOT);
        if (email.length()>254 || email.startsWith(".") || email.contains("..") || email.contains(".@")
                || !email.matches("[a-z0-9_.+%-]{1,64}@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请填写有效邮箱");
        }
        return email;
    }
    private void count(byte[] bucket,int limit) {
        long hour=System.currentTimeMillis()/3600000;
        db.update((dialect.postgres()
                ? "INSERT INTO mail_rate VALUES(?,?,1) ON CONFLICT(bucket,window_start) DO UPDATE SET hits=mail_rate.hits+1"
                : "INSERT INTO mail_rate VALUES(?,?,1) ON DUPLICATE KEY UPDATE hits=hits+1"),bucket,hour);
        if (db.queryForObject("SELECT hits FROM mail_rate WHERE bucket=? AND window_start=?",Integer.class,bucket,hour)>limit)
            throw limited();
    }
    private ResponseStatusException limited() {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"发送过于频繁，请稍后再试");
    }
    public Issued send(String value,String ip) {
        String address=normalize(value);
        String batch=UUID.randomUUID().toString();
        String code=String.format(Locale.ROOT,"%06d",random.nextInt(1_000_000));
        byte[] key=digest("address",address);
        byte[] hash=digest(PURPOSE,address,batch,code);
        tx.executeWithoutResult(status->{
            count(digest("origin",ip),40);
            count(key,8);
            db.update((dialect.postgres() ? """
                INSERT INTO registration_challenge(address_key,purpose,batch_id,code_digest,created_at,expires_at,state)
                VALUES(?,?,?,?,statement_timestamp(),statement_timestamp()+interval '5 minute','SENDING')
                ON CONFLICT(address_key) DO NOTHING
                """ : """
                INSERT INTO registration_challenge(address_key,purpose,batch_id,code_digest,created_at,expires_at,state)
                VALUES(?,?,?,?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3)+INTERVAL 5 MINUTE,'SENDING')
                ON DUPLICATE KEY UPDATE address_key=address_key
                """),key,PURPOSE,batch,hash);
            String existing=db.queryForObject("SELECT batch_id FROM registration_challenge WHERE address_key=? FOR UPDATE",String.class,key);
            if(!batch.equals(existing) && db.update((dialect.postgres() ? """
                UPDATE registration_challenge SET batch_id=?,code_digest=?,created_at=statement_timestamp(),
                expires_at=statement_timestamp()+interval '5 minute',attempts=0,state='SENDING'
                WHERE address_key=? AND created_at<=statement_timestamp()-interval '60 second'
                """ : """
                UPDATE registration_challenge SET batch_id=?,code_digest=?,created_at=CURRENT_TIMESTAMP(3),
                expires_at=CURRENT_TIMESTAMP(3)+INTERVAL 5 MINUTE,attempts=0,state='SENDING'
                WHERE address_key=? AND created_at<=CURRENT_TIMESTAMP(3)-INTERVAL 60 SECOND
                """),batch,hash,key)!=1) throw limited();
        });
        try {
            mail.deliver(address,code);
        } catch (RuntimeException failure) {
            db.update("UPDATE registration_challenge SET state='FAILED' WHERE batch_id=?",batch);
            throw failure;
        }
        if(db.update("UPDATE registration_challenge SET state='READY' WHERE batch_id=? AND state='SENDING' AND expires_at>CURRENT_TIMESTAMP(3)",batch)!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"验证码已被更新，请重新获取");
        return new Issued(batch,300,60);
    }

    /** 调用方在账号事务内执行。校验失败返回空值，使失败计数正常提交。 */
    public Optional<String> consume(RegisterRequest input) {
        String address=normalize(input.email());
        byte[] key=digest("address",address);
        var result=db.query("""
                SELECT code_digest FROM registration_challenge
                WHERE address_key=? AND purpose=? AND batch_id=? AND expires_at>CURRENT_TIMESTAMP(3)
                AND state='READY' AND attempts<5 FOR UPDATE
                """,(r,n)->r.getBytes(1),key,PURPOSE,input.batchId());
        if(result.size()!=1) return Optional.empty();
        if(!MessageDigest.isEqual(result.getFirst(),digest(PURPOSE,address,input.batchId(),input.code()))) {
            db.update("""
                UPDATE registration_challenge SET state=CASE WHEN attempts>=4 THEN 'LOCKED' ELSE 'READY' END,
                attempts=attempts+1 WHERE address_key=?
                """,key);
            return Optional.empty();
        }
        if(db.update("UPDATE registration_challenge SET state='USED' WHERE address_key=? AND state='READY' AND expires_at>CURRENT_TIMESTAMP(3)",key)!=1)
            return Optional.empty();
        return Optional.of(address);
    }
    public void bind(long userId, String address) {
        db.update("INSERT INTO verified_email(user_id,email) VALUES (?,?)",userId,address);
    }
    @Scheduled(fixedDelay=600000)
    public void expire() {
        db.update((dialect.postgres()
                ? "DELETE FROM registration_challenge WHERE address_key IN (SELECT address_key FROM registration_challenge WHERE expires_at<statement_timestamp()-interval '10 minute' ORDER BY expires_at,address_key LIMIT 1000 FOR UPDATE SKIP LOCKED)"
                : "DELETE FROM registration_challenge WHERE expires_at<CURRENT_TIMESTAMP(3)-INTERVAL 10 MINUTE LIMIT 1000"));
        db.update((dialect.postgres()
                ? "DELETE FROM mail_rate WHERE (bucket,window_start) IN (SELECT bucket,window_start FROM mail_rate WHERE window_start<? ORDER BY window_start,bucket LIMIT 1000 FOR UPDATE SKIP LOCKED)"
                : "DELETE FROM mail_rate WHERE window_start<? LIMIT 1000"),System.currentTimeMillis()/3600000-1);
    }
}
