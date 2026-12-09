package com.enjoyrent.coupon;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;
import static com.enjoyrent.coupon.Coupons.*;

/** 管理房东本人发行的优惠券。发布、停止与核对均以活动行锁串行处理。 */
@Service
public class CouponCampaigns {
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final CouponStream streams;
    private static final String SELECT = """
            SELECT c.*, (SELECT COUNT(*) FROM user_coupon u WHERE u.campaign_id=c.id AND u.used_at IS NOT NULL) used,
            (SELECT COUNT(*) FROM user_coupon u WHERE u.campaign_id=c.id AND u.used_at IS NULL AND u.use_until<=UTC_TIMESTAMP(3)) expired
            FROM coupon_campaign c
            """;

    /** 使用分阶段的本地事务区分草稿冻结、预热和对外开放。 */
    public CouponCampaigns(BusinessStore db, PlatformTransactionManager manager, CouponStream streams) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.streams = streams;
    }

    /** 所有管理操作均检查角色与发行账号，查不到时不披露其他活动的信息。 */
    private Campaign own(long id, BusinessActor actor, boolean lock) {
        actor.require("OWNER");
        var row = db.one(SELECT + " WHERE c.id=? AND c.owner_user_id=?" + (lock ? " FOR UPDATE" : ""), id, actor.userId());
        if (row == null) throw missing();
        return Campaign.of(row);
    }

    /** 返回持久库存和券的实际使用、过期数量。 */
    public PageResult<Campaign> list(BusinessActor actor, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        var rows = db.list(SELECT + " WHERE c.owner_user_id=? ORDER BY c.id DESC LIMIT ? OFFSET ?", actor.userId(), size, (page-1)*size);
        return new PageResult<>(rows.stream().map(Campaign::of).toList(), page, size,
                db.count("SELECT COUNT(*) FROM coupon_campaign WHERE owner_user_id=?", actor.userId()));
    }

    /** 创建草稿或以版本条件编辑已有草稿，发行账号取自登录身份。 */
    public Campaign save(Long id, Draft d, BusinessActor actor) {
        actor.require("OWNER");
        if (!d.claimStart().isBefore(d.claimEnd()) || d.useUntil().isBefore(d.claimEnd())) {
            throw bad("领券开始须早于结束，用券截止不得早于领券结束");
        }
        return tx.execute(t -> {
            var args = new ArrayList<Object>(List.of(d.name().trim(), d.thresholdFen(), d.discountFen(), d.total(), d.total(),
                    Timestamp.from(d.claimStart()), Timestamp.from(d.claimEnd()), Timestamp.from(d.useUntil())));
            long key;
            if (id == null) {
                args.add(actor.userId());
                key = db.insert("INSERT INTO coupon_campaign(name,threshold_fen,discount_fen,total,remaining,claim_start,claim_end,use_until,owner_user_id) VALUES(?,?,?,?,?,?,?,?,?)", args.toArray());
            } else {
                var campaign = own(id, actor, true);
                if (!campaign.status().equals("DRAFT") || !Objects.equals(d.version(), campaign.version())) {
                    throw conflict("仅可修改当前版本的草稿");
                }
                args.add(id);
                db.update("UPDATE coupon_campaign SET name=?,threshold_fen=?,discount_fen=?,total=?,remaining=?,claim_start=?,claim_end=?,use_until=?,version=version+1 WHERE id=?", args.toArray());
                key = id;
            }
            return own(key, actor, false);
        });
    }

    /** 任何无法证明已就绪的结果均保持关闭。 */
    private void requireReady(String answer) {
        if (!"OK".equals(answer)) throw CouponStream.unavailable();
    }

    /** 先在 MySQL 冻结规则，再预热关闭的入口。持久状态提交后才允许 Redis 接受租客请求。 */
    public Campaign publish(long id, BusinessActor actor) {
        tx.executeWithoutResult(t -> {
            var c = own(id, actor, true);
            if (c.status().equals("DRAFT")) {
                if (db.count("SELECT COUNT(*) FROM coupon_campaign WHERE id=? AND claim_end>UTC_TIMESTAMP(3)", id)==0) {
                    throw conflict("领券时间已结束");
                }
                db.update("UPDATE coupon_campaign SET status='PREPARING',version=version+1 WHERE id=?", id);
            } else if (!Set.of("OPEN", "PREPARING").contains(c.status())) throw conflict("活动已停止");
        });
        tx.executeWithoutResult(t -> {
            var c = own(id, actor, true);
            if (c.status().equals("OPEN")) return;
            if (!c.status().equals("PREPARING")) throw conflict("活动已停止");
            requireReady(streams.gate(id,"prepare",c.version(),c.claimStart().toEpochMilli(),c.claimEnd().toEpochMilli(),c.remaining()));
            db.update("UPDATE coupon_campaign SET status='OPEN' WHERE id=?", id);
        });
        return tx.execute(t -> {
            var c = own(id, actor, true);
            if (!c.status().equals("OPEN")) throw conflict("活动已停止");
            requireReady(streams.gate(id, "open"));
            return c;
        });
    }

    /** 与受理脚本使用同一 Redis 时钟记录停止时刻，已受理任务和已发券保持有效。 */
    public Campaign stop(long id, BusinessActor actor) {
        return tx.execute(t -> {
            var c = own(id, actor, true);
            if (c.status().equals("STOPPED")) return c;
            if (!Set.of("OPEN", "PREPARING").contains(c.status())) throw conflict("草稿尚未发布");
            long cutoff = Long.parseLong(streams.gate(id, "stop", c.status()));
            db.update("UPDATE coupon_campaign SET status='STOPPED',stopped_at=? WHERE id=?", new Timestamp(cutoff), id);
            return own(id, actor, false);
        });
    }

    /** 暂停入口并锁住发券事务，用保留的全部任务与已发券逐项核对。证据不足时入口保持关闭。 */
    public Campaign repair(long id, BusinessActor actor) {
        return tx.execute(t -> {
            var c = own(id, actor, true);
            if (!Set.of("OPEN", "STOPPED").contains(c.status())) throw conflict("活动尚未开放");
            streams.gate(id, "pause");
            var tasks = streams.retained(id, c.version());
            var claims = new HashMap<String,BusinessStore.Row>();
            var rows = db.list("""
                    SELECT q.*,u.id ticket_id,u.tenant_user_id ticket_tenant,u.campaign_id ticket_campaign
                    FROM coupon_claim q LEFT JOIN user_coupon u ON u.claim_id=q.claim_id WHERE q.campaign_id=?
                    """, id);
            for (var row : rows) claims.put(row.text("claim_id"), row);
            long issued = db.count("SELECT COUNT(*) FROM user_coupon WHERE campaign_id=?", id);
            if (c.total()-issued != c.remaining()) throw CouponStream.unavailable();
            var args = new ArrayList<Object>(List.of("repair", c.version(), c.claimStart().toEpochMilli(),
                    c.claimEnd().toEpochMilli(), 0, c.status(), tasks.size(), 0));
            var tenants = new HashSet<Long>();
            var ids = new HashSet<UUID>();
            int pending = 0, matched = 0;
            for (var task : tasks) {
                String claim = task.claimId().toString();
                if (task.campaignId()!=id || task.version()!=c.version() || !tenants.add(task.tenantId()) || !ids.add(task.claimId())) {
                    throw CouponStream.unavailable();
                }
                var row = claims.remove(claim);
                if (row == null) {
                    pending++;
                } else {
                    boolean success = row.text("status").equals("SUCCESS");
                    if (row.number("tenant_user_id") != task.tenantId() || row.number("campaign_version") != task.version()
                            || row.time("accepted_at").toEpochMilli() != task.acceptedAt() || row.text("status").equals("PROCESSING")
                            || !Objects.equals(row.nullable("coupon_id"), row.nullable("ticket_id"))
                            || (success && (row.number("ticket_tenant") != task.tenantId() || row.number("ticket_campaign") != id))) {
                        throw CouponStream.unavailable();
                    }
                    if (success) matched++;
                }
                args.add(task.tenantId());
                args.add(claim);
                args.add(row!=null && row.number("return_stock")==1 ? "1" : "0");
            }
            if (!claims.isEmpty() || issued!=matched || pending>c.remaining()) throw CouponStream.unavailable();
            args.set(4, c.remaining()-pending);
            args.set(7, pending);
            requireReady(streams.gate(id, args.toArray()));
            return c;
        });
    }
}

