package com.enjoyrent.promotion.controller;

import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.infrastructure.file.FileTestImages;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证房东、创作者、租客和管理员通过两个前端完成同一笔推广成交，核对预约归因与奖励账务。
 * 四个独立 Edge 会话在关键阶段等待本测试检查隔离库。测试直接写库仅限授予独立管理员身份和推进两个时间字段。
 */
@ActiveProfiles("demo")
class CrossRoleBrowserLiveIT extends CreatorHttpTestSupport {
    @Autowired RewardService rewards;

    /** 启动浏览器并按约定顺序处理检查点，任一页面操作或持久化校验失败都会终止本次验收。 */
    @Test
    void twoFrontendsCompleteOnePromotedRentalAndReconcileItsLedger() throws Exception {
        assertThat(db.queryForObject("SELECT DATABASE()", String.class)).matches("enjoy_rent_wallet_test_[0-9a-f]{32}");
        long adminId = 0;
        Path fixtures = Files.createDirectory(files.resolve("synthetic"));
        int width = 128;
        for (String name : List.of("portrait", "emblem", "deed", "home", "owner-proof", "tenant-proof")) {
            Files.write(fixtures.resolve(name + ".png"), FileTestImages.image("png", width++, 96));
        }
        var builder = new ProcessBuilder("node", "frontend-user/e2e/cross-role-browser-live.mjs", Integer.toString(port))
                .directory(Path.of("..").toRealPath().toFile())
                .redirectError(files.resolve("node-stderr.log").toFile());
        // 四个账号都由浏览器生成并注册，子进程无需数据库或中间件凭据。
        builder.environment().keySet().removeIf(key -> key.matches("(?i)(MYSQL_.*|.*PASSWORD.*|.*SECRET.*|.*TOKEN.*)"));
        var process = builder.start();
        process.onExit().orTimeout(210, TimeUnit.SECONDS).exceptionally(failure -> process.destroyForcibly());
        var stages = List.of("admin", "identity", "published", "accepted", "paid", "arrived", "draft", "review",
                "disputed", "settle", "complete");
        int next = 0;
        try (var events = process.inputReader(StandardCharsets.UTF_8);
             var input = process.outputWriter(StandardCharsets.UTF_8)) {
            reply(input, json.writeValueAsString(Map.of("fixtures", fixtures.toAbsolutePath().toString())));
            for (String line; (line = events.readLine()) != null;) {
                if (!line.startsWith("CROSS_ROLE ")) {
                    continue;
                }
                System.out.println(line);
                if (!line.startsWith("CROSS_ROLE CHECK ")) {
                    continue;
                }
                String stage = line.substring("CROSS_ROLE CHECK ".length());
                assertThat(stage).isEqualTo(stages.get(next));
                next++;
                switch (stage) {
                    case "admin" -> adminId = grantAdmin();
                    case "identity" -> checkIdentityOnly(adminId);
                    case "published" -> checkListing(adminId);
                    case "accepted" -> checkAccepted(adminId);
                    case "paid" -> moveIntoArrivalWindow();
                    case "arrived" -> checkArrival();
                    case "draft" -> checkIntent();
                    case "review" -> checkProofs();
                    case "disputed" -> checkDispute();
                    case "settle" -> checkAndSettle();
                    case "complete" -> checkLedger();
                    default -> throw new AssertionError("未知的浏览器检查点");
                }
                reply(input, stage);
            }
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).as("Edge 旅程退出码，见 CROSS_ROLE 日志").isZero();
            assertThat(next).isEqualTo(stages.size());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /** 通知浏览器当前检查点已通过。逐行刷新管道，避免浏览器在事务核对前继续操作。 */
    private void reply(Writer input, String line) throws IOException {
        input.write(line + "\n");
        input.flush();
    }

    /** 在隔离库中读取唯一的数值结果。若查询意外命中多条记录，直接让本次验收失败。 */
    private long scalar(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    /** 只向首个经公开注册流程创建的新账号授予独立管理员身份，并返回其编号。 */
    private long grantAdmin() {
        long id = scalar("SELECT id FROM app_user");
        assertThat(db.queryForList("SELECT role FROM user_role WHERE user_id=?", String.class, id)).containsExactly("TENANT");
        assertThat(db.update("INSERT INTO user_role(user_id,role) VALUES(?, 'ADMIN')", id)).isOne();
        return id;
    }

    /** 检查首套住房仍在等待产权审核时，已通过的身份申请不会单独授予房东权限。 */
    private void checkIdentityOnly(long admin) {
        assertThat(scalar("""
                SELECT COUNT(*) FROM owner_application a JOIN owner_housing_application h ON h.identity_application_id=a.id
                WHERE a.status='APPROVED' AND a.reviewer_user_id=? AND a.applicant_user_id<>?
                  AND h.applicant_user_id=a.applicant_user_id AND h.status='PENDING'
                """, admin, admin)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM user_role WHERE role='OWNER'")).isZero();
    }

    /** 核对产权和上架房源属于同一位已获授权的房东，并确认独立管理员批准了当前版本。 */
    private void checkListing(long admin) {
        assertThat(scalar("""
                SELECT COUNT(*) FROM rental_property p JOIN owner_housing_application h ON h.rental_property_id=p.id
                 JOIN user_role u ON u.user_id=p.owner_user_id AND u.role='OWNER'
                 JOIN review_event e ON e.subject_type='PROPERTY' AND e.subject_id=p.id
                WHERE h.applicant_user_id=p.owner_user_id AND h.reviewer_user_id=? AND h.status='APPROVED'
                  AND e.reviewer_user_id=? AND e.decision='APPROVED' AND p.status='APPROVED' AND p.published
                """, admin, admin)).isOne();
    }

    /** 从预约回查推广点击、合作、帖子和创作者审核，确认只有到场预算被预留。 */
    private void checkAccepted(long admin) {
        assertThat(scalar("SELECT COUNT(*) FROM app_user")).isEqualTo(4);
        assertThat(scalar("SELECT COUNT(*) FROM user_role WHERE role='ADMIN'")).isOne();
        assertThat(scalar("""
                SELECT COUNT(*) FROM booking b JOIN promotion_touch t ON b.tenant_user_id=t.tenant_user_id AND t.unit_id=b.unit_id
                 JOIN cooperation c ON c.id=t.cooperation_id AND c.owner_user_id=b.owner_user_id AND c.unit_id=b.unit_id
                 JOIN community_post p ON p.id=t.post_id AND p.cooperation_id=c.id AND p.author_user_id=c.creator_user_id
                 JOIN creator_application a ON a.applicant_user_id=p.author_user_id
                WHERE b.status='ACCEPTED' AND c.status='ACTIVE' AND p.status='PUBLIC'
                  AND a.status='APPROVED' AND a.reviewer_user_id=? AND a.applicant_user_id<>?
                  AND c.arrival_fen=2000 AND c.deal_fen=100000 AND b.tenant_user_id<>c.creator_user_id
                  AND b.source_json->>'$.postId'=p.id AND b.source_json->>'$.cooperationId'=c.id
                """, admin, admin)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM deposit_transaction")).isZero();
        assertThat(scalar("SELECT COUNT(*) FROM reward_claim")).isZero();
        checkBudget(148000, 2000);
    }

    /** 核对真实付款流水及奖励尚未产生，再把唯一的已付款预约移入当前到场核验时段。 */
    private void moveIntoArrivalWindow() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM booking_payment p JOIN deposit_transaction t ON t.booking_id=p.booking_id
                WHERE p.status='PAID' AND p.amount_fen=5000 AND t.kind='PAY' AND t.amount_fen=5000
                """)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM reward_claim")).isZero();
        long id = scalar("SELECT id FROM booking WHERE status='PAID' AND starts_at>UTC_TIMESTAMP(3)");
        assertThat(db.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=? AND status='PAID'", id)).isOne();
    }

    /** 验证到场码核验成功后新建唯一的待结算到场奖励，复核费用计算及冻结余额。 */
    private void checkArrival() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM booking b JOIN reward_claim r ON r.booking_id=b.id
                WHERE b.status='ARRIVED' AND b.arrived_at IS NOT NULL AND r.kind='ARRIVAL_REWARD'
                  AND r.status='WAITING' AND r.gross_fen=2000 AND r.fee_fen=12 AND r.net_fen=1988
                """)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM reward_claim")).isOne();
        checkBudget(148000, 2000);
    }

    /** 验证线下意向固定本次有效到场的来源，另行预留完整成交奖励并保留约二十四小时的确认期。 */
    private void checkIntent() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM lease_intent i JOIN booking b ON i.booking_id=b.id
                 JOIN wallet_reservation w ON i.deal_reservation_id=w.id
                WHERE i.status='DRAFT' AND i.unit_id=b.unit_id AND i.owner_user_id=b.owner_user_id
                  AND i.tenant_user_id=b.tenant_user_id AND i.source_json=b.source_json
                  AND i.deadline BETWEEN UTC_TIMESTAMP(3)+INTERVAL 1435 MINUTE AND UTC_TIMESTAMP(3)+INTERVAL 1445 MINUTE
                  AND NOT i.owner_confirmed AND NOT i.tenant_confirmed
                  AND w.purpose='DEAL_REWARD' AND w.amount_fen=100000 AND w.status='RESERVED'
                """)).isOne();
        checkBudget(48000, 102000);
    }

    /** 确认双方分别上传了属于本人的私有凭证，人工审核完成前保持预约款和成交预留。 */
    private void checkProofs() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM lease_intent i
                 JOIN file_object o ON o.id=i.owner_evidence_json->>'$[0]' AND o.uploader_user_id=i.owner_user_id
                 JOIN file_object t ON t.id=i.tenant_evidence_json->>'$[0]' AND t.uploader_user_id=i.tenant_user_id
                WHERE i.status='REVIEW' AND i.owner_confirmed AND i.tenant_confirmed AND o.id<>t.id
                  AND o.purpose='LEASE_EVIDENCE' AND t.purpose='LEASE_EVIDENCE'
                  AND o.visibility='PRIVATE' AND t.visibility='PRIVATE' AND o.sha256<>t.sha256
                """)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM reward_claim WHERE kind='DEAL_REWARD'")).isZero();
        assertThat(scalar("SELECT COUNT(*) FROM booking_payment WHERE status='PAID'")).isOne();
        checkBudget(48000, 102000);
    }

    /** 原租客只对到场奖励提出异议。成交奖励、到场状态与预约款抵租不受影响。 */
    private void checkDispute() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM reward_claim r JOIN booking b ON r.booking_id=b.id
                JOIN operation_event e ON e.subject_type='REWARD' AND e.subject_id=r.id
                WHERE r.kind='ARRIVAL_REWARD' AND r.status='DISPUTED' AND b.status='ARRIVED'
                AND e.action='DISPUTE' AND e.actor_user_id=b.tenant_user_id
                """)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM reward_claim WHERE kind='DEAL_REWARD' AND status='WAITING'")).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM booking_payment WHERE status='RENT_CREDIT' AND amount_fen=5000")).isOne();
        checkBudget(48000, 102000);
    }

    /** 核对抵租和两笔奖励的异议期。提前调用结算应无账务变化，推进到期时间后重复调用不得重复划款。 */
    private void checkAndSettle() {
        assertThat(scalar("""
                SELECT COUNT(*) FROM operation_event e JOIN reward_claim r ON e.subject_id=r.id
                JOIN user_role u ON u.user_id=e.actor_user_id AND u.role='ADMIN'
                WHERE e.subject_type='REWARD' AND e.action='APPROVE' AND r.kind='ARRIVAL_REWARD'
                """)).isOne();
        assertThat(scalar("""
                SELECT COUNT(*) FROM lease_intent i JOIN reward_claim r ON r.intent_id=i.id AND r.booking_id=i.booking_id
                WHERE i.status='ACTIVE' AND r.kind='DEAL_REWARD' AND r.gross_fen=100000 AND r.fee_fen=600 AND r.net_fen=99400
                """)).isOne();
        assertThat(scalar("SELECT COUNT(*) FROM booking_payment WHERE status='RENT_CREDIT' AND amount_fen=5000")).isOne();
        var claims = db.queryForList("""
                SELECT id FROM reward_claim WHERE status='WAITING'
                AND eligible_at BETWEEN UTC_TIMESTAMP(3)+INTERVAL 2875 MINUTE AND UTC_TIMESTAMP(3)+INTERVAL 2885 MINUTE ORDER BY id
                """, Long.class);
        assertThat(claims).hasSize(2);
        for (long id : claims) {
            rewards.settle(id);
        }
        assertThat(scalar("SELECT COUNT(*) FROM wallet_transaction WHERE kind IN ('REWARD_NET','REWARD_FEE')")).isZero();
        checkBudget(48000, 102000);
        for (long id : claims) {
            assertThat(db.update("""
                    UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND
                    WHERE id=? AND status='WAITING'
                    """, id)).isOne();
            rewards.settle(id);
            rewards.settle(id);
        }
        checkLedger();
    }

    /** 通过预约的房东编号核对本人钱包可用和冻结余额，参数以分为单位。 */
    private void checkBudget(long available, long frozen) {
        assertThat(scalar("""
                SELECT COUNT(*) FROM wallet_account a JOIN booking b ON a.owner_user_id=b.owner_user_id
                WHERE a.available_fen=? AND a.frozen_fen=?
                """, available, frozen)).isOne();
    }

    /** 在结算后和页面核账后分别确认预留已结清、奖励和费用只入账一次、每笔交易分录守恒。 */
    private void checkLedger() {
        checkBudget(48000, 0);
        assertThat(scalar("""
                SELECT COUNT(*) FROM reward_claim r JOIN wallet_reservation w ON w.id=r.reservation_id
                 JOIN wallet_account a ON a.owner_user_id=r.creator_user_id
                WHERE r.status='SETTLED' AND w.status='SETTLED' AND w.amount_fen=r.gross_fen
                  AND a.available_fen=101388 AND a.frozen_fen=0
                """)).isEqualTo(2);
        assertThat(scalar("""
                SELECT COUNT(*) FROM operation_event e JOIN reward_claim r ON e.subject_id=r.id
                WHERE e.subject_type='REWARD' AND e.action='SETTLE' AND e.actor_kind='SYSTEM'
                """)).isEqualTo(2);
        assertThat(scalar("SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'")).isEqualTo(612);
        assertThat(scalar("SELECT SUM(available_fen+frozen_fen) FROM wallet_account")).isZero();
        assertThat(db.queryForList("""
                SELECT t.kind FROM deposit_transaction t JOIN deposit_entry e ON t.id=e.transaction_id
                WHERE t.amount_fen=5000 AND t.amount_fen=e.amount_fen AND t.kind=e.kind ORDER BY t.id
                """, String.class)).containsExactly("PAY", "RENT_CREDIT");
        assertThat(db.queryForList("SELECT kind FROM wallet_transaction", String.class)).containsExactlyInAnyOrder(
                "SIMULATED_TOP_UP", "SIMULATED_TOP_UP", "RESERVE", "RESERVE", "REWARD_NET", "REWARD_NET", "REWARD_FEE", "REWARD_FEE");
        assertThat(scalar("""
                SELECT COUNT(*) FROM (
                    SELECT t.id FROM wallet_transaction t LEFT JOIN wallet_entry e ON t.id=e.transaction_id
                    GROUP BY t.id HAVING COUNT(e.id)<2 OR SUM(e.delta_fen)<>0
                ) unbalanced
                """)).isZero();
    }
}
