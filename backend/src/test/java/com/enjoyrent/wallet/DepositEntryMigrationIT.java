package com.enjoyrent.wallet;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import static org.assertj.core.api.Assertions.*;

/** 在随机独立MySQL库验证正式迁移脚本，覆盖旧账保留、异常阻止切换及迁移后的约束。 */
class DepositEntryMigrationIT {
    private WalletTestDatabase database;
    private JdbcTemplate jdbc;
    private long tenant;
    private long owner;

    /** 使用旧版结构准备独立测试数据，不读取或修改业务库。 */
    @BeforeEach void setup() throws Exception {
        database=new WalletTestDatabase();jdbc=new JdbcTemplate(database.source());
        try(var stream=Objects.requireNonNull(getClass().getResourceAsStream("/db/deposit_legacy.sql"))){
            execute(new String(stream.readAllBytes(),StandardCharsets.UTF_8),";");
        }
        tenant=user();owner=user();
    }

    /** 清理当前测试自行创建的随机库。 */
    @AfterEach void close() throws Exception {if(database!=null)database.close();}

    /** 合并全部业务类型，同时完整保留旧分录、流水ID和不可变保护。 */
    @Test void migratesAllKindsAndPreservesOriginalEntries() throws Exception {
        long booking=booking();
        for(String kind:List.of("PAY","REFUND","RENT_CREDIT","COMPENSATE")){
            long id=transaction(booking,kind);
            String from=kind.equals("PAY")?"SIMULATION":"ESCROW:"+booking;
            String to=switch(kind){case "PAY"->"ESCROW:"+booking;case "REFUND"->"TENANT:"+tenant;case "RENT_CREDIT"->"RENT:"+booking;default->"OWNER:"+owner;};
            entry(id,from,-5000);entry(id,to,5000);
        }
        var originals=jdbc.queryForList("SELECT * FROM deposit_entry ORDER BY id");
        var transactions=jdbc.queryForList("SELECT * FROM deposit_transaction ORDER BY id");
        migrate(true);
        assertThat(jdbc.queryForList("SELECT * FROM deposit_entry_legacy ORDER BY id")).isEqualTo(originals);
        assertThat(jdbc.queryForList("SELECT * FROM deposit_transaction ORDER BY id")).isEqualTo(transactions);
        var transfers=jdbc.queryForList("SELECT * FROM deposit_entry ORDER BY id");
        assertThat(transfers).hasSize(4);
        for(var transfer:transfers){
            String kind=(String)transfer.get("kind");
            assertThat(transfer).containsEntry("amount_fen",5000L);
            assertThat(transfer.get("from_id")).isEqualTo(kind.equals("PAY")?Long.toString(tenant):"PLATFORM_ESCROW");
            assertThat(transfer.get("to_id")).isEqualTo(kind.equals("PAY")?"PLATFORM_ESCROW":Long.toString(kind.equals("REFUND")?tenant:owner));
        }
        for(String table:List.of("deposit_entry","deposit_entry_legacy","deposit_transaction")){
            String column=table.equals("deposit_entry")?"amount_fen":table.equals("deposit_entry_legacy")?"delta_fen":"amount_fen";
            assertThatThrownBy(()->jdbc.update("UPDATE "+table+" SET "+column+"="+column)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->jdbc.update("DELETE FROM "+table)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='deposit_transaction' AND column_name='kind'",String.class)).isEqualTo("enum");
        long next=transaction(booking(),"PAY");
        jdbc.update("INSERT INTO deposit_entry(transaction_id,from_id,to_id,kind) VALUES(?,?, 'PLATFORM_ESCROW','PAY')",next,Long.toString(tenant));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_entry",Long.class)).isEqualTo(5);
        assertThatThrownBy(()->migrate(true)).isInstanceOf(SQLException.class);
    }

    /** 未产生流水的旧库也能切换为新结构。 */
    @Test void migratesEmptyLedger() throws Exception {
        migrate(true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_entry",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_entry_legacy",Long.class)).isZero();
    }

    /** 不完整分录在任何账本DDL修改之前被拒绝。 */
    @Test void rejectsIncompletePairBeforeChangingLedger() {
        long id=transaction(booking(),"PAY");entry(id,"SIMULATION",-5000);
        assertThatThrownBy(()->migrate(true)).isInstanceOf(SQLException.class).hasMessageContaining("exact balanced pair");
        assertOriginalSchema();
    }

    /** 即使金额平衡，错误收款科目仍阻止迁移。 */
    @Test void rejectsBalancedPairWithWrongAccounts() {
        long booking=booking(),id=transaction(booking,"REFUND");
        entry(id,"ESCROW:"+booking,-5000);entry(id,"TENANT:"+owner,5000);
        assertThatThrownBy(()->migrate(true)).isInstanceOf(SQLException.class).hasMessageContaining("exact balanced pair");
        assertOriginalSchema();
    }

    /** 旧字符串列可能允许小写类型，迁移必须在修改表结构前拒绝非标准枚举名称。 */
    @Test void rejectsNonCanonicalKindBeforeChangingLedger() {
        long booking=booking(),id=transaction(booking,"pay");
        entry(id,"SIMULATION",-5000);entry(id,"ESCROW:"+booking,5000);
        assertThatThrownBy(()->migrate(true)).isInstanceOf(SQLException.class).hasMessageContaining("invalid transaction");
        assertOriginalSchema();
    }

    /** 显式停写确认是执行迁移的必要前提。 */
    @Test void requiresWritesPausedAcknowledgement() {
        assertThatThrownBy(()->migrate(false)).isInstanceOf(SQLException.class).hasMessageContaining("pause deposit writes");
        assertOriginalSchema();
    }

    /** 核验拒绝后原表结构仍在且没有创建归档或中间表。 */
    private void assertOriginalSchema(){
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='deposit_entry' AND column_name='account_code'",Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('deposit_entry_new','deposit_entry_legacy')",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='deposit_transaction' AND column_name='kind'",String.class)).isEqualTo("varchar");
    }

    /** 在同一个连接设置操作确认并执行MySQL客户端风格的正式脚本，遇错立即停止。 */
    private void migrate(boolean paused) throws Exception {
        Path root=Files.exists(Path.of("infra/sql"))?Path.of(""):Path.of("..");
        String sql=Files.readString(root.resolve("infra/sql/migrate_deposit_entry_to_transfers.sql"));
        try(Connection connection=database.source().getConnection();Statement statement=connection.createStatement()){
            statement.execute("SET @deposit_entry_migration_writes_paused="+(paused?"1":"NULL"));
            for(String part:clean(sql).replaceAll("(?m)^DELIMITER.*$","").split("\\$\\$"))if(!part.isBlank())statement.execute(part);
        }
    }

    /** 装入不含存储过程的旧表测试夹具。 */
    private void execute(String sql,String separator) throws Exception {
        try(Connection connection=database.source().getConnection();Statement statement=connection.createStatement()){
            for(String part:clean(sql).split(separator))if(!part.isBlank())statement.execute(part);
        }
    }

    /** 去掉整行注释，不改动SQL中的字符串或过程体。 */
    private String clean(String sql){return sql.replaceAll("(?m)^\\s*--.*$","");}

    /** 新建一个虚构用户。 */
    private long user(){return insert("INSERT INTO app_user(username,password_hash) VALUES(?,'test-only')","mig_"+UUID.randomUUID().toString().replace("-","").substring(0,20));}

    /** 新建只包含迁移所需参与者的预约。 */
    private long booking(){return insert("INSERT INTO booking(tenant_user_id,owner_user_id) VALUES(?,?)",tenant,owner);}

    /** 新增不可修改的旧版交易。 */
    private long transaction(long booking,String kind){return insert("INSERT INTO deposit_transaction(booking_id,kind,operation_key,reason) VALUES(?,?,?,'migration test')",booking,kind,UUID.randomUUID().toString());}

    /** 新增旧版单侧分录，支持构造不完整或科目错误的历史记录。 */
    private void entry(long transaction,String account,long amount){jdbc.update("INSERT INTO deposit_entry(transaction_id,account_code,delta_fen) VALUES(?,?,?)",transaction,account,amount);}

    /** 通过JDBC创建记录并返回主键。 */
    private long insert(String sql,Object... args){
        var holder=new GeneratedKeyHolder();jdbc.update(connection->{var statement=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)statement.setObject(i+1,args[i]);return statement;},holder);
        return Objects.requireNonNull(holder.getKey()).longValue();
    }
}
