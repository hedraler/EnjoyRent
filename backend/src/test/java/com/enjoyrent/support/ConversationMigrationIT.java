package com.enjoyrent.support;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.sql.*;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class ConversationMigrationIT {
    private static void script(Connection connection, Path path) throws Exception {
        String sql=Files.readString(path).replaceAll("(?m)^\\s*--.*$", "");
        try (var stmt=connection.createStatement()) {
            for (String part:sql.split(";")) if (!part.isBlank()) stmt.execute(part);
        }
    }

    @Test void historicMessagesSharesNoticesAndAliasesSurviveTheUpgrade() throws Exception {
        try (var db=new WalletTestDatabase(); var connection=db.source().getConnection()) {
            var jdbc=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            Path sql=Path.of("../infra/sql");
            script(connection,Path.of("src/test/resources/chat/legacy.sql"));
            jdbc.update("INSERT INTO app_user(id,username,password_hash) VALUES(11,'chat_a','fixture'),(22,'chat_b','fixture')");
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(11,'OWNER'),(22,'OWNER'),(11,'CREATOR'),(22,'CREATOR')");
            jdbc.update("INSERT INTO rental_property VALUES(41,22),(42,22),(43,11),(44,22),(45,22)");
            jdbc.update("INSERT INTO community_post VALUES(81),(82)");
            jdbc.update("INSERT INTO conversation(id,user_low,user_high,context_type,context_id) VALUES(10,11,22,'PROPERTY',41)");
            script(connection,sql.resolve("migrate_user_conversation_context.sql"));
            jdbc.update("""
                INSERT INTO conversation(id,user_low,user_high,context_type,context_id) VALUES
                (12,11,22,'PROPERTY',42),(13,11,22,'PROPERTY',43),(14,11,22,'USER',0),
                (15,11,22,'POST',81),(16,11,22,'PROPERTY',44),(17,11,22,'PROPERTY',45)
                """);
            for (int[] row:new int[][]{{101,10},{102,12},{103,13},{104,14},{105,15},{106,16},{107,16},{108,17},{109,17}})
                jdbc.update("INSERT INTO consultation_message(id,conversation_id,sender_user_id,body,request_id) VALUES(?,?,11,?,UUID())",row[0],row[1],"历史消息 "+row[0]);
            jdbc.update("INSERT INTO message_post_share VALUES(106,81),(108,82)");
            jdbc.update("INSERT INTO post_share_request(id,sender_user_id,post_id,request_id,note,recipients_json) VALUES(31,11,81,UUID(),'历史消息 107','[22]'),(32,11,82,UUID(),'历史消息 109','[22]')");
            jdbc.update("INSERT INTO post_share_recipient VALUES(31,22,16,106,107),(32,22,17,108,109)");
            jdbc.update("INSERT INTO notification(user_id,title,subject_type,subject_id,read_at) VALUES(22,'留言','CONVERSATION',12,'2025-08-08 01:02:03.456'),(22,'留言','CONVERSATION',10,NULL),(11,'留言','CONVERSATION',14,NULL),(22,'预约','BOOKING',12,NULL),(22,'第二条留言','CONVERSATION',12,NULL)");
            String unread="SELECT COUNT(DISTINCT subject_id) FROM notification WHERE user_id=22 AND subject_type='CONVERSATION' AND read_at IS NULL";
            assertThat(jdbc.queryForObject(unread,Integer.class)).isEqualTo(2);
            var messages=jdbc.queryForList("SELECT id,sender_user_id,body,request_id,created_at FROM consultation_message ORDER BY id");
            var notices=jdbc.queryForList("SELECT id,user_id,title,read_at,created_at FROM notification ORDER BY id");
            var shares=jdbc.queryForList("SELECT request_id,recipient_user_id,post_message_id,note_message_id FROM post_share_recipient ORDER BY request_id");
            script(connection,sql.resolve("prepare_chat_scope_evidence.sql"));
            jdbc.update("INSERT INTO conversation_scope_evidence VALUES(17,'PERSONAL','OWNER','fixture-reviewed-both-participants')");
            script(connection,sql.resolve("migrate_conversation_scopes.sql"));
            assertThat(jdbc.queryForList("SELECT legacy_id FROM conversation_legacy_map WHERE resolution='PENDING' ORDER BY legacy_id",Long.class)).containsExactly(14L,15L,16L);
            script(connection,sql.resolve("migrate_conversation_merge_targets.sql"));
            script(connection,sql.resolve("drop_legacy_chat_tables.sql"));
            script(connection,sql.resolve("migrate_conversation_merge_targets.sql"));
            script(connection,sql.resolve("drop_legacy_chat_tables.sql"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('conversation_legacy_map','conversation_scope_evidence')",Integer.class)).isZero();

            assertThat(jdbc.queryForList("SELECT id,sender_user_id,body,request_id,created_at FROM consultation_message ORDER BY id")).isEqualTo(messages);
            assertThat(jdbc.queryForList("SELECT id,user_id,title,read_at,created_at FROM notification ORDER BY id")).isEqualTo(notices);
            assertThat(jdbc.queryForList("SELECT request_id,recipient_user_id,post_message_id,note_message_id FROM post_share_recipient ORDER BY request_id")).isEqualTo(shares);
            assertThat(jdbc.queryForList("SELECT subject_id FROM notification ORDER BY id",Long.class)).containsExactly(10L,10L,14L,12L,10L);
            assertThat(jdbc.queryForObject(unread,Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT conversation_id FROM consultation_message ORDER BY id",Long.class)).containsExactly(10L,10L,13L,14L,15L,16L,16L,10L,10L);
            assertThat(jdbc.queryForList("SELECT CONCAT(context_type,context_id) FROM consultation_message ORDER BY id",String.class)).containsExactly(
                    "PROPERTY41","PROPERTY42","PROPERTY43",null,"POST81","POST81","POST81","POST82","POST82");
            assertThat(jdbc.queryForList("SELECT conversation_id FROM post_share_recipient ORDER BY request_id",Long.class)).containsExactly(16L,10L);
            assertThat(jdbc.queryForList("SELECT CAST(recipients_json->>'$[0]' AS UNSIGNED) FROM post_share_request ORDER BY id",Long.class)).containsExactly(16L,10L);
            assertThat(jdbc.queryForList("SELECT id FROM conversation WHERE merged_into_id=10 ORDER BY id",Long.class)).containsExactly(12L,17L);
            var store=new BusinessStore(jdbc);
            var a=new BusinessActor(11,Set.of("ROLE_TENANT","ROLE_OWNER"));
            var b=new BusinessActor(22,Set.of("ROLE_TENANT","ROLE_OWNER"));
            assertThat(ChatAccess.member(store,12,a,ChatScope.PERSONAL,false).number("id")).isEqualTo(10);
            assertThat(ChatAccess.member(store,17,b,ChatScope.OWNER,false).number("id")).isEqualTo(10);
            assertThat(ChatAccess.member(store,13,a,ChatScope.OWNER,false).number("id")).isEqualTo(13);
            for(long id:new long[]{12,14,15,16}) assertThatThrownBy(()->ChatAccess.member(store,id,a,ChatScope.OWNER,false))
                .isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(404));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE() AND table_name='conversation' AND referenced_table_name='app_user'",Integer.class)).isEqualTo(2);
            assertThatThrownBy(()->jdbc.update("INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(22,'OWNER',11,'PERSONAL')")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->jdbc.update("INSERT INTO conversation(user_low,user_high) VALUES(11,22)")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            jdbc.update("INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(11,'OWNER',22,'OWNER')");
            long ownerPair=jdbc.queryForObject("SELECT id FROM conversation WHERE low_scope='OWNER' AND high_scope='OWNER'",Long.class);
            assertThat(ChatAccess.member(store,ownerPair,a,ChatScope.OWNER,false).number("id")).isEqualTo(ownerPair);
            assertThat(ChatAccess.member(store,ownerPair,b,ChatScope.OWNER,false).number("id")).isEqualTo(ownerPair);
            System.out.println("CHAT_MIGRATION legacy=7 canonical=2 pending=3 verifiedAliases=2 messages=9 notices=5 shares=2 unread=2->1");
        }
    }
}
