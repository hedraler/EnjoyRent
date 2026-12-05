package com.enjoyrent.wallet;

import com.enjoyrent.infrastructure.migration.CreatorRoleMigration;
import com.enjoyrent.promotion.dto.PromotionContracts.Source;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 使用真实旧结构验证创作者迁移的保留性、重复执行和中断恢复。测试仅操作随机独立MySQL库，不启动HTTP服务或修改业务库。 */
class CreatorRoleMigrationIT {
    private WalletTestDatabase database;
    private JdbcTemplate jdbc;
    private List<String> migration;
    private long owner,creator,tenant,unit,property,cooperation,booking,reward;
    private String source;

    /** 从保留的旧版DDL和虚构业务记录建立隔离场景，包含双角色、生成列、账款与历史快照。 */
    @BeforeEach void setup() throws Exception {
        database=new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql");
        jdbc=new JdbcTemplate(database.source());
        try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/db/creator_role_legacy.sql"))){execute(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        Path root=Files.exists(Path.of("infra/sql"))?Path.of(""):Path.of("..");
        migration=statements(Files.readString(root.resolve("infra/sql/migrate_creator_role.sql")));
        jdbc.execute("ALTER TABLE user_role DROP CHECK ck_user_role_role, ADD CONSTRAINT ck_user_role_role CHECK(role IN ('TENANT','OWNER','PROMOTER','CREATOR','ADMIN'))");
        owner=user();creator=user();tenant=user();
        jdbc.update("INSERT INTO user_role(user_id,role,created_at) VALUES(?,'TENANT','2026-01-01'),(?,'PROMOTER','2026-01-02'),(?,'CREATOR','2026-01-03')",creator,creator,creator);
        jdbc.update("INSERT INTO promoter_profile(user_id,display_name,bio,rules_version) VALUES(?,'虚构创作者','测试资料','v1')",creator);
        long verified=insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'测试产权人')","0".repeat(64));
        property=insert("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'ROOM',?,'APPROVED',TRUE)",owner,verified,"1".repeat(64));
        unit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'A')",property);
        cooperation=insert("INSERT INTO cooperation(unit_id,owner_user_id,promoter_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id,status,accepted_at) VALUES(?,?,?,1000,0,'v1',UTC_TIMESTAMP(3)+INTERVAL 1 DAY,?,'ACTIVE',UTC_TIMESTAMP(3))",unit,owner,creator,UUID.randomUUID().toString());
        long post=insert("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,cooperation_id) VALUES(?,'测试旧帖','正文','[]',?)",creator,cooperation);
        long touch=insert("INSERT INTO promotion_touch(tenant_user_id,post_id,cooperation_id,unit_id) VALUES(?,?,?,?)",tenant,post,cooperation,unit);
        source="{\"touchId\":"+touch+",\"postId\":"+post+",\"cooperationId\":"+cooperation+",\"promoterUserId\":"+creator+",\"arrivalFen\":1000,\"dealFen\":0,\"feePerMille\":6,\"rulesVersion\":\"v1\"}";
        booking=insert("INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,starts_at,property_snapshot_json,source_json) VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3)+INTERVAL 1 DAY,'{}',?)",unit,property,tenant,owner,verified,UUID.randomUUID().toString(),source);
        long account=insert("INSERT INTO wallet_account(account_code,owner_user_id,account_type,frozen_fen) VALUES(?,?,'USER',1000)","USER:"+owner,owner);
        long tx=insert("INSERT INTO wallet_transaction(operation_key,request_hash,account_id,kind,business_type,business_key,amount_fen,available_after,frozen_after,note) VALUES(?, ?,?,'RESERVE','ARRIVAL_REWARD','legacy',1000,0,1000,'测试预留')",UUID.randomUUID().toString(),"0".repeat(64),account);
        jdbc.update("INSERT INTO wallet_entry(transaction_id,account_id,entry_number,bucket,delta_fen,balance_after) VALUES(?,?,1,'AVAILABLE',-1000,0),(?,?,2,'FROZEN',1000,1000)",tx,account,tx,account);
        long reservation=insert("INSERT INTO wallet_reservation(account_id,purpose,business_key,amount_fen,status,reserve_transaction_id) VALUES(?,'ARRIVAL_REWARD','legacy',1000,'RESERVED',?)",account,tx);
        reward=insert("INSERT INTO reward_claim(booking_id,kind,owner_user_id,promoter_user_id,reservation_id,gross_fen,fee_fen,net_fen,eligible_at) VALUES(?,'ARRIVAL_REWARD',?,?,?,1000,6,994,UTC_TIMESTAMP(3)+INTERVAL 2 DAY)",booking,owner,creator,reservation);
    }

    /** 清理当前随机库及连接池，不接触其他数据库。 */
    @AfterEach void close() throws Exception {if(database!=null)database.close();}

    /** 角色、档案和资金归属完成改名，历史来源保留原始字节，重复执行不会新增记录。 */
    @Test void preservesRelationsMoneyAndSnapshotsAcrossRepeatedMigration() throws Exception {
        try(Connection db=database.source().getConnection()){CreatorRoleMigration.migrate(db,migration);CreatorRoleMigration.migrate(db,migration);assertThat(CreatorRoleMigration.complete(db)).isTrue();}
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='CREATOR'",Long.class,creator)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE role='PROMOTER'",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT DATE(created_at) FROM user_role WHERE user_id=? AND role='CREATOR'",String.class,creator)).isEqualTo("2026-01-02");
        assertThat(jdbc.queryForObject("SELECT display_name FROM creator_profile WHERE user_id=?",String.class,creator)).isEqualTo("虚构创作者");
        assertThat(jdbc.queryForObject("SELECT creator_user_id FROM cooperation WHERE id=?",Long.class,cooperation)).isEqualTo(creator);
        assertThat(jdbc.queryForObject("SELECT creator_user_id FROM reward_claim WHERE id=?",Long.class,reward)).isEqualTo(creator);
        assertThat(jdbc.queryForObject("SELECT net_fen FROM reward_claim WHERE id=?",Long.class,reward)).isEqualTo(994);
        assertThat(jdbc.queryForObject("SELECT SUM(delta_fen) FROM wallet_entry",Long.class)).isZero();
        assertThat(new ObjectMapper().readTree(jdbc.queryForObject("SELECT source_json FROM booking WHERE id=?",String.class,booking))).isEqualTo(new ObjectMapper().readTree(source));
        assertThatThrownBy(()->jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'PROMOTER')",tenant)).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /** DDL在表改名后中断仍可续跑，生成列唯一约束和禁止本人合作的约束继续有效。 */
    @Test void resumesPartialMigrationAndRetainsConstraints() throws Exception {
        jdbc.execute(migration.get(1));jdbc.execute(migration.get(2));
        try(Connection db=database.source().getConnection()){CreatorRoleMigration.migrate(db,migration);CreatorRoleMigration.verify(db);}
        assertThat(jdbc.queryForObject("SELECT active_creator FROM cooperation WHERE id=?",Long.class,cooperation)).isEqualTo(creator);
        String sql="INSERT INTO cooperation(unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id) VALUES(?,?,?,1000,0,'v1',UTC_TIMESTAMP(3)+INTERVAL 1 DAY,?)";
        assertThatThrownBy(()->jdbc.update(sql,unit,owner,creator,UUID.randomUUID().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,unit,owner,owner,UUID.randomUUID().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,unit,owner,Long.MAX_VALUE,UUID.randomUUID().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /** 历史来源可读为创作者字段，新响应和新快照只输出新名称。 */
    @Test void readsLegacySourceWithoutEmittingLegacyField(){ObjectMapper json=new ObjectMapper();Source value=json.readValue(source,Source.class);assertThat(value.creatorUserId()).isEqualTo(creator);assertThat(json.writeValueAsString(value)).contains("\"creatorUserId\"").doesNotContain("promoterUserId");}

    /** 为本测试创建不会与其他场景共享的虚构账号。 */
    private long user(){return insert("INSERT INTO app_user(username,password_hash) VALUES(?,'test-only')","migration_"+UUID.randomUUID().toString().substring(0,20));}

    /** 插入虚构记录并返回数据库主键，所有参数使用绑定值。 */
    private long insert(String sql,Object... args){var holder=new GeneratedKeyHolder();jdbc.update(db->{var stmt=db.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)stmt.setObject(i+1,args[i]);return stmt;},holder);return Objects.requireNonNull(holder.getKey()).longValue();}

    /** 解析仓库固定迁移脚本，测试与显式安装工具共用相同DDL。 */
    private List<String> statements(String text){return Arrays.stream(text.replaceAll("(?m)^\\s*--.*$","").split(";")).map(String::trim).filter(sql->!sql.isEmpty()).toList();}

    /** 在隔离库初始化保留的旧版结构。 */
    private void execute(String text){for(String sql:statements(text))jdbc.execute(sql);}
}
