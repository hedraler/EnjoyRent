package com.enjoyrent.booking;

import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

final class ScopedChatScenario {
    private final OrdersDesktopLiveIT app;
    private final String password = "Chat!" + UUID.randomUUID();
    ScopedChatScenario(OrdersDesktopLiveIT app) { this.app = app; }

    record Account(long id, String username) {}
    private Account account(boolean multiRole) {
        String name="chat_"+UUID.randomUUID().toString().substring(0,10);
        long id=app.auth.register(new RegisterRequest(name,password)).id();
        if (multiRole) app.jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER'),(?,'CREATOR')",id,id);
        return new Account(id,name);
    }

    void verify() throws Exception {
        var a=account(true); var b=account(true); var visitor=account(false);
        long identity=app.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'测试产权人')");
        app.jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?),(?,?)",a.id,identity,b.id,identity);
        long photo=app.photograph(b.id,"living-room.jpg",FilePurpose.PUBLIC_IMAGE);
        var bh=app.home(b.id,identity,"松园","向南一居",photo);
        var bh2=app.home(b.id,identity,"青园","朝东两居",photo);
        var ah=app.home(a.id,identity,"宁园","向西一居",photo);
        long co=app.insert("""
            INSERT INTO cooperation(unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id)
            VALUES(?,?,?,100,100,'1',UTC_TIMESTAMP()+INTERVAL 30 DAY,UUID())
            """,bh.unitId(),b.id,a.id);
        long post=app.insert("INSERT INTO community_post(author_user_id,title,body,photo_ids_json) VALUES(?,'周末看房记录','公开普通帖','[]')",b.id);
        // 已核实的旧链接指向一个没有消息的会话。个人对个人会话留给双方同时发起。
        long canonical=app.insert("INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,'PERSONAL',?,'OWNER')",a.id,b.id);
        long alias=app.insert("INSERT INTO conversation(user_low,user_high,legacy_only) VALUES(?,?,TRUE)",a.id,b.id);
        app.jdbc.update("INSERT INTO conversation_legacy_map VALUES(?,?,'PROPERTY',?,'PROPERTY_LANDLORD','VERIFIED')",alias,canonical,bh.propertyId());
        var fixture=Map.of("a",a,"b",b,"visitor",visitor,"first",bh,"second",bh2,"reverse",ah,
                "cooperation",co,"post",post,"alias",alias,"canonical",canonical);
        Path log=OrdersDesktopLiveIT.files.resolve("chat-live.log");
        var builder=new ProcessBuilder("node","frontend-user/e2e/scoped-chat-live.mjs",String.valueOf(app.port))
                .directory(Path.of("..").toRealPath().toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("CHAT_FIXTURE",app.json.writeValueAsString(fixture));
        builder.environment().put("CHAT_PASSWORD",password);
        var child=builder.start();
        try {
            boolean finished=child.waitFor(245,TimeUnit.SECONDS);
            String output=Files.readString(log);
            System.out.print(output);
            assertThat(finished).as("chat scenario timed out: %s",output).isTrue();
            assertThat(child.exitValue()).as("chat scenario: %s",output).isZero();
        } finally { if(child.isAlive()) child.destroyForcibly(); }
        assertThat(app.jdbc.queryForObject("SELECT COUNT(*) FROM conversation WHERE user_low=? AND user_high=? AND legacy_only=0",Integer.class,a.id,b.id)).isEqualTo(3);
        assertThat(app.jdbc.queryForObject("SELECT COUNT(*) FROM post_share_recipient r JOIN post_share_request q ON q.id=r.request_id WHERE q.sender_user_id=?",Integer.class,a.id)).isEqualTo(2);
        assertThat(app.jdbc.queryForObject("""
                SELECT COUNT(*) FROM consultation_message m JOIN conversation c ON c.id=m.conversation_id
                WHERE c.user_low=? AND c.user_high=? AND (m.context_type IS NOT NULL OR m.context_id IS NOT NULL)
                """,Integer.class,a.id,b.id)).isZero();
        app.jdbc.update("DELETE FROM user_role WHERE user_id=? AND role='CREATOR'",b.id);
        var detail=app.chat.conversationDetail(alias,new BusinessActor(a.id,Set.of("ROLE_TENANT")),ChatScope.PERSONAL);
        assertThat(detail.other().hasCreatorRole()).isFalse();
        assertThat(detail.other().hasOwnerRole()).isTrue();
        assertThat(detail.other().chatScope()).isEqualTo(ChatScope.OWNER);
        assertThat(detail.id()).isEqualTo(canonical);
    }
}
