package com.enjoyrent.support.notice;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** 在旧收件箱完成主游标回填后，验证工单补录、错误接收者过滤及增量安装。 */
class CaseNoticeBackfillIT {
    /** 验证主游标完成后仍能分批补齐结案通知，保留已读状态、排除错投，且重复执行迁移不会重复入箱。 */
    @Test void resumesLegacyCasesAfterCompletedCursorAndSurvivesMigration() throws Exception {
        try(var db=new WalletTestDatabase("enjoy_rent_schema.sql","migrate_phase3_outbox.sql","migrate_phase4.sql")) {
            var sql=new JdbcTemplate(db.source());
            sql.update("INSERT INTO app_user(id,username,password_hash) VALUES(11,'notice_owner','fixture'),(12,'notice_peer','fixture')");
            sql.update("""
                    INSERT INTO support_case(reporter_user_id,subject_type,subject_id,reason,evidence_json,status,resolution)
                    WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<502)
                    SELECT 11,'BOOKING',i,'旧版举报原因不得进入收件箱','[]',IF(i=502,'OPEN','CLOSED'),'核查资料不可复制' FROM seq
                    """);
            sql.update("""
                    INSERT INTO notification(user_id,title,subject_type,subject_id,read_at)
                    SELECT reporter_user_id,'运营申诉已有处理结论','CASE',id,IF(MOD(id,2)=0,created_at,NULL) FROM support_case
                    """);
            sql.update("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(12,'错投','CASE',1)");
            long last=sql.queryForObject("SELECT MAX(id) FROM notification",Long.class);
            sql.update("UPDATE notice_backfill_progress SET last_id=?,upper_id=? WHERE singleton=1",last,last);
            var tx=new TransactionTemplate(new DataSourceTransactionManager(db.source()));
            var fill=new NoticeBackfill(new BusinessStore(sql),tx);
            fill.run(null);
            fill.run(null);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_entry",Long.class)).isEqualTo(501L);
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM business_notice_entry b JOIN notification n ON n.id=b.notice_id
                    WHERE b.user_id=11 AND b.subject_type='CASE' AND b.action='RESOLVE' AND b.audience='TENANT'
                      AND b.read_at <=> n.read_at AND b.booking_id IS NULL AND b.contract_id IS NULL AND b.home_title IS NULL
                    """,Long.class)).isEqualTo(501L);
            assertThat(sql.queryForObject("SELECT COUNT(read_at) FROM business_notice_entry",Long.class)).isEqualTo(250L);
            assertThat(sql.queryForObject("SELECT last_id FROM notice_backfill_progress WHERE singleton=1",Long.class)).isEqualTo(last);
            sql.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE user_id=11 AND subject_id=1");
            assertThat(sql.queryForObject("SELECT COUNT(read_at) FROM business_notice_entry",Long.class)).isEqualTo(251L);

            Path scripts=Files.isDirectory(Path.of("infra/sql"))?Path.of("infra/sql"):Path.of("../infra/sql");
            var change=new ResourceDatabasePopulator(new FileSystemResource(scripts.resolve("migrate_case_notices.sql")));
            change.execute(db.source());
            change.execute(db.source());
            sql.update("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(11,'旧节点结案','CASE',1),(12,'错投','CASE',2)");
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_entry WHERE title='旧节点结案'",Long.class)).isOne();
            fill.run(null);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_entry",Long.class)).isEqualTo(502L);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_entry WHERE user_id=12",Long.class)).isZero();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_backfill WHERE subject_type='CASE'",Long.class)).isEqualTo(502L);
        }
    }
}
