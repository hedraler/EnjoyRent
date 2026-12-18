package com.enjoyrent.admin;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.business.OperationAudit;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.identity.service.LoginSessionStore;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static com.enjoyrent.common.business.BusinessRules.*;

/** 运营查询只返回各工作台所需字段，角色授予仍由原有的身份审核和独立管理员授权流程完成。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminOperations {
    private final BusinessStore db;
    private final OperationAudit audit;
    private final LoginSessionStore sessions;
    private final ObjectMapper json;

    /** 汇总管理工作台的待审事项、业务规模和统计时间。各待办数量对应可直接筛选的业务队列。 */
    public record Overview(long owners, long housing, long properties, long creators,
                           long bookingReviews, long intentReviews, long rewardDisputes, long openCases,
                           long accounts, long published, long publicPosts, long activeCooperations,
                           long bookings, long contracts, long waitingRewards, Instant asOf) {}

    /** 提供账号的角色、启用状态和最近一次状态审计编号，供管理员核对与办理。 */
    public record Account(long id, String username, List<String> roles, boolean enabled,
                          Instant createdAt, long revision) {}

    /** 接收账号目标状态、已读版本及处理依据，不接受角色变更。 */
    public record AccountDecision(@NotNull Boolean enabled, @NotNull @Min(0) Long revision,
                                  @NotBlank @Size(min = 5, max = 500) String reason) {}

    /** 供管理员核对社区正文、照片、推广归属与可见性。隐藏的帖子附最近一次隐藏依据。 */
    public record ModeratedPost(long id, long authorUserId, String author, String title, String body,
                                List<Long> photoFileIds, Long cooperationId, String status,
                                long version, Instant createdAt, String hiddenReason) {}

    /** 列出出租单元、合作双方和两项独立报价。到场与成交金额均以分为单位。 */
    public record Partnership(long id, long propertyId, long unitId, long ownerUserId, String owner,
                              long creatorUserId, String creator, long arrivalFen, long dealFen,
                              String status, Instant expiresAt, Instant createdAt, String reason) {}

    /** 同一事务快照内查询有明确处置入口的待办，合作过期不依赖定时任务已写回状态。 */
    public Overview overview(BusinessActor actor) {
        actor.require("ADMIN");
        Row row = db.one("""
                SELECT (SELECT COUNT(*) FROM owner_application WHERE status='PENDING') owners,
                 (SELECT COUNT(*) FROM owner_housing_application WHERE status='PENDING') housing,
                 (SELECT COUNT(*) FROM rental_property WHERE status='PENDING') properties,
                 (SELECT COUNT(*) FROM creator_application WHERE status='PENDING') creators,
                 (SELECT COUNT(*) FROM booking WHERE status='REVIEW') bookings_review,
                 (SELECT COUNT(*) FROM lease_intent WHERE status IN ('REVIEW','DISPUTED')) intents_review,
                 (SELECT COUNT(*) FROM reward_claim WHERE status='DISPUTED') reward_disputes,
                 (SELECT COUNT(*) FROM support_case WHERE status='OPEN') open_cases,
                 (SELECT COUNT(*) FROM app_user) accounts,
                 (SELECT COUNT(*) FROM rental_property WHERE published=TRUE AND status='APPROVED') published,
                 (SELECT COUNT(*) FROM community_post WHERE status='PUBLIC') public_posts,
                 (SELECT COUNT(*) FROM cooperation WHERE status='ACTIVE' AND expires_at>UTC_TIMESTAMP(3)) active_cooperations,
                 (SELECT COUNT(*) FROM booking) bookings,
                 (SELECT COUNT(*) FROM lease_contract WHERE status='ACTIVE') contracts,
                 (SELECT COUNT(*) FROM reward_claim WHERE status='WAITING') waiting_rewards,
                 UTC_TIMESTAMP(3) as_of
                """);
        return new Overview(row.number("owners"), row.number("housing"), row.number("properties"), row.number("creators"),
                row.number("bookings_review"), row.number("intents_review"), row.number("reward_disputes"), row.number("open_cases"),
                row.number("accounts"), row.number("published"), row.number("public_posts"), row.number("active_cooperations"),
                row.number("bookings"), row.number("contracts"), row.number("waiting_rewards"), row.time("as_of"));
    }

    private static final String ACCOUNT_FIELDS = """
            u.id,u.username,u.enabled,u.created_at,
            (SELECT GROUP_CONCAT(r.role ORDER BY r.role) FROM user_role r WHERE r.user_id=u.id) granted_roles,
            COALESCE((SELECT MAX(e.id) FROM operation_event e WHERE e.subject_type='ACCOUNT' AND e.subject_id=u.id),0) revision
            """;

    /** 将聚合的角色列表和最近一次审计编号转换为账号视图，无角色时返回空列表。 */
    private Account account(Row row) {
        String roles = row.text("granted_roles");
        return new Account(row.number("id"), row.text("username"), roles == null ? List.of() : List.of(roles.split(",")),
                row.number("enabled") == 1, row.time("created_at"), row.number("revision"));
    }

    /** 按用户分页并保留每个账号的完整角色列表，筛选单个角色时也不丢失其他身份。 */
    public PageResult<Account> accounts(BusinessActor actor, String role, Boolean enabled, Long id, int page, int size) {
        actor.require("ADMIN");
        if (!Set.of("", "OWNER", "CREATOR", "TENANT", "ADMIN").contains(role)) throw bad("角色类型无效");
        String from = " FROM app_user u WHERE 1=1";
        List<Object> bind = new ArrayList<>();
        if (id != null) { from += " AND u.id=?"; bind.add(positive(id)); }
        if (enabled != null) { from += " AND u.enabled=?"; bind.add(enabled); }
        if (!role.isEmpty()) {
            from += " AND EXISTS(SELECT 1 FROM user_role f WHERE f.user_id=u.id AND f.role=?)";
            bind.add(role);
        }
        return page(ACCOUNT_FIELDS, from, "u.id", bind, page, size, this::account);
    }

    /** 对同一账号串行办理。审核版本来自只追加的审计记录，同一决定重复提交不会重复产生审计。 */
    @Transactional
    public Account decide(BusinessActor actor, long id, AccountDecision decision) {
        actor.require("ADMIN");
        if (actor.userId() == id) throw forbidden();
        Row locked = db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE", positive(id));
        if (locked == null) throw missing();
        Account current = account(db.one("SELECT " + ACCOUNT_FIELDS + " FROM app_user u WHERE u.id=?", id));
        if (current.roles().contains("ADMIN")) throw forbidden();
        if (decision.reason().strip().length() < 5) throw bad("请填写至少 5 字的处理依据");
        if (current.enabled() == decision.enabled()) return current;
        if (decision.revision() != current.revision()) throw conflict("账号状态已更新，请刷新后核对");
        db.update("UPDATE app_user SET enabled=? WHERE id=?", decision.enabled(), id);
        long revision = audit.audit(actor, "ACCOUNT", id, decision.enabled() ? "ENABLE" : "DISABLE", decision.reason().strip());
        // Redis 许可缺失或写入失败时回滚 MySQL。若后续提交失败，最多要求该账号重新登录。
        sessions.revokeAll(id);
        return new Account(id, current.username(), current.roles(), decision.enabled(), current.createdAt(), revision);
    }

    /** 按状态、帖子和合作编号筛选内容，仅为已隐藏的帖子读取最近一次隐藏记录。 */
    public PageResult<ModeratedPost> posts(BusinessActor actor, String status, Long id, Long cooperationId, int page, int size) {
        actor.require("ADMIN");
        if (!Set.of("", "PUBLIC", "HIDDEN").contains(status)) throw bad("帖子状态无效");
        String from = " FROM community_post p JOIN app_user u ON u.id=p.author_user_id WHERE 1=1";
        List<Object> bind = new ArrayList<>();
        if (id != null) { from += " AND p.id=?"; bind.add(positive(id)); }
        if (cooperationId != null) { from += " AND p.cooperation_id=?"; bind.add(positive(cooperationId)); }
        if (!status.isEmpty()) { from += " AND p.status=?"; bind.add(status); }
        return page("""
                p.id,p.author_user_id,u.username,p.title,p.body,p.photo_ids_json,p.cooperation_id,p.status,p.version,p.created_at,
                CASE WHEN p.status='HIDDEN' THEN
                (SELECT e.detail FROM operation_event e WHERE e.subject_type='POST' AND e.subject_id=p.id
                  AND e.action='HIDE' ORDER BY e.id DESC LIMIT 1) END hidden_reason
                """, from, "p.id", bind, page, size, row -> new ModeratedPost(row.number("id"),
                row.number("author_user_id"), row.text("username"), row.text("title"), row.text("body"),
                List.of(json.readValue(row.text("photo_ids_json"), Long[].class)), row.nullable("cooperation_id"),
                row.text("status"), row.number("version"), row.time("created_at"), row.text("hidden_reason")));
    }

    /** 按双方任一账号筛选合作，将已过期的待处理或生效记录统一按到期状态查询与展示。 */
    public PageResult<Partnership> partnerships(BusinessActor actor, String status, Long id, Long userId, int page, int size) {
        actor.require("ADMIN");
        if (!Set.of("", "PENDING", "ACTIVE", "REJECTED", "REVOKED", "EXPIRED").contains(status)) throw bad("合作状态无效");
        String effective = "CASE WHEN c.status IN ('PENDING','ACTIVE') AND c.expires_at<=UTC_TIMESTAMP(3) THEN 'EXPIRED' ELSE c.status END";
        String from = """
                 FROM cooperation c JOIN rental_unit u ON u.id=c.unit_id
                 JOIN app_user o ON o.id=c.owner_user_id JOIN app_user a ON a.id=c.creator_user_id WHERE 1=1
                """;
        List<Object> bind = new ArrayList<>();
        if (!status.isEmpty()) { from += " AND " + effective + "=?"; bind.add(status); }
        if (id != null) { from += " AND c.id=?"; bind.add(positive(id)); }
        if (userId != null) {
            from += " AND (c.owner_user_id=? OR c.creator_user_id=?)";
            bind.add(positive(userId)); bind.add(userId);
        }
        return page("""
                c.id,c.owner_user_id,o.username owner_name,c.creator_user_id,a.username creator_name,u.property_id,
                c.unit_id,c.arrival_fen,c.deal_fen,c.expires_at,c.created_at,c.reason,
                """ + effective + " effective_status", from, "c.id", bind, page, size, row -> new Partnership(row.number("id"),
                row.number("property_id"), row.number("unit_id"), row.number("owner_user_id"), row.text("owner_name"),
                row.number("creator_user_id"), row.text("creator_name"), row.number("arrival_fen"), row.number("deal_fen"),
                row.text("effective_status"), row.time("expires_at"), row.time("created_at"), row.text("reason")));
    }

    /** 拒绝非正数的业务编号，避免将错误的筛选参数当成不限编号。 */
    private long positive(long id) {
        if (id <= 0) throw bad("编号必须为正整数");
        return id;
    }

    /** fields、from 和 orderId 仅来自本类的静态 SQL 片段。所有客户端参数均经占位符绑定。 */
    private <T> PageResult<T> page(String fields, String from, String orderId, List<Object> bind,
                                    int page, int size, Function<Row, T> map) {
        PageResult.validate(page, size);
        long total = db.count("SELECT COUNT(*) " + from, bind.toArray());
        if (total <= (long) (page - 1) * size) return new PageResult<>(List.of(), page, size, total);
        bind.add(size);
        bind.add((page - 1) * size);
        var rows = db.list("SELECT " + fields + " " + from + " ORDER BY " + orderId + " DESC LIMIT ? OFFSET ?", bind.toArray());
        return new PageResult<>(rows.stream().map(map).toList(), page, size, total);
    }
}
