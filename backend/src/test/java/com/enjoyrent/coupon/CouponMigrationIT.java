package com.enjoyrent.coupon;

import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

/** 在隔离 MySQL 中迁移原版付款表，验证历史款项、旧检查名称与不可变凭据触发器。 */
class CouponMigrationIT {
    /** 执行项目的增量 SQL，保留升级前存在的两笔历史付款。 */
    @Test void migrationPreservesOldReceipts() throws Exception {
        Path root=Files.isDirectory(Path.of("infra/sql"))?Path.of("infra/sql"):Path.of("../infra/sql");
        try(var db=new WalletTestDatabase()){
            var jdbc=new JdbcTemplate(db.source());
            var src=Files.readString(root.resolve("enjoy_rent_schema.sql")).replaceAll("(?m)^\\s*--.*$","");
            String old;
            try(var in=getClass().getResourceAsStream("/coupon/legacy-rent-payment.sql")){old=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            for(var sql:src.split(";")){
                String s=sql.trim();if(s.isEmpty() || s.startsWith("CREATE TABLE IF NOT EXISTS coupon_") || s.startsWith("CREATE TABLE IF NOT EXISTS user_coupon")) continue;
                jdbc.execute(s.startsWith("CREATE TABLE IF NOT EXISTS rent_payment (")?old:s);
            }
            assertThat(jdbc.queryForObject("SELECT VERSION()",String.class)).startsWith("8.4.");
            assertThat(jdbc.queryForObject("SELECT check_clause FROM information_schema.check_constraints WHERE constraint_schema=DATABASE() AND constraint_name='rent_payment_chk_2'",String.class)).contains("paid_fen","amount_fen","credit_fen");
            jdbc.update("INSERT INTO app_user(id,username,password_hash) VALUES(1,'legacy_owner','x'),(2,'legacy_tenant','x')");
            jdbc.update("INSERT INTO verified_owner(id,identity_hash,legal_name) VALUES(1,SHA2('legacy',256),'旧房东')");
            jdbc.update("INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,address_key) VALUES(1,1,1,'WHOLE',SHA2('legacy home',256))");
            jdbc.update("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(1,1,'WHOLE')");
            jdbc.update("INSERT INTO booking(id,unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,starts_at,property_snapshot_json) VALUES(1,1,1,2,1,1,UUID(),UTC_TIMESTAMP(),'{}')");
            jdbc.update("INSERT INTO lease_intent(id,booking_id,unit_id,tenant_user_id,owner_user_id,owner_evidence_json,tenant_evidence_json,deadline) VALUES(1,1,1,2,1,'[]','[]',UTC_TIMESTAMP())");
            jdbc.update("INSERT INTO lease_contract(id,intent_id,unit_id,owner_user_id,tenant_user_id,owner_username,tenant_username,monthly_rent_fen,start_date,end_date,term_months,payment_cycle_months,body_text,body_sha256,deadline,owner_signed_at) VALUES(1,1,1,1,2,'owner','tenant',300000,'2025-01-01','2025-03-01',2,1,'旧合同',SHA2('old',256),UTC_TIMESTAMP(),UTC_TIMESTAMP())");
            for(int i=1;i<=2;i++)jdbc.update("INSERT INTO rent_bill(id,contract_id,period_no,period_start,period_end,due_at,amount_fen,status,paid_at) VALUES(?,1,?,'2025-01-01','2025-02-01',UTC_TIMESTAMP(),300000,'PAID',UTC_TIMESTAMP())",i,i);
            jdbc.update("INSERT INTO deposit_transaction(id,booking_id,kind,operation_key,reason) VALUES(1,1,'RENT_CREDIT','test-credit','首期预约款抵扣')");
            jdbc.update("INSERT INTO rent_payment(bill_id,tenant_user_id,owner_user_id,request_id,amount_fen,credit_fen,paid_fen,deposit_transaction_id) VALUES(1,2,1,UUID(),300000,5000,295000,1),(2,2,1,UUID(),300000,0,300000,NULL)");
            String original="SELECT id,bill_id,request_id,amount_fen,credit_fen,paid_fen,deposit_transaction_id,created_at FROM rent_payment ORDER BY id";
            var receipts=jdbc.queryForList(original);
            for(var sql:Files.readString(root.resolve("migrate_owner_coupons.sql")).replaceAll("(?m)^\\s*--.*$","").split(";"))if(!sql.isBlank())jdbc.execute(sql);
            assertThat(jdbc.queryForList(original)).isEqualTo(receipts);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rent_payment WHERE coupon_id IS NULL AND coupon_discount_fen=0",Integer.class)).isEqualTo(2);
            assertThatThrownBy(()->jdbc.update("UPDATE rent_payment SET paid_fen=paid_fen WHERE id=1")).hasMessageContaining("append only");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('coupon_campaign','coupon_claim','user_coupon')",Integer.class)).isEqualTo(3);
            System.out.println("COUPON_MIGRATION mysql="+jdbc.queryForObject("SELECT VERSION()",String.class)+" oldReceipts=2 unchanged=2 historicalDiscount=0 immutable=true");
        }
    }
}
