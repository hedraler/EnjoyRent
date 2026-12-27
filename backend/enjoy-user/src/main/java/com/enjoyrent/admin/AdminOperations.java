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

    private final com.enjoyrent.transport.InternalClient client;
    private final com.enjoyrent.identity.service.PublicProfiles profiles;
    private final AdminReads reads;

    /** 本地四项计数共用一条 SQL 和同一语句快照，远程各服务仍执行自己的授权检查。 */
    private long[] counts(String name) {
        if ("user".equals(name)) {
            var row = db.one("""
                    SELECT (SELECT COUNT(*) FROM owner_application WHERE status='PENDING') AS owners,
                           (SELECT COUNT(*) FROM owner_housing_application WHERE status='PENDING') AS housing,
                           (SELECT COUNT(*) FROM creator_application WHERE status='PENDING') AS creators,
                           (SELECT COUNT(*) FROM app_user) AS accounts
                    """);
            return new long[]{row.number("owners"), row.number("housing"),
                    row.number("creators"), row.number("accounts")};
        }
        long[] values = client.call(name, "/internal/overview", true, long[].class);
        int expected = "trade".equals(name) ? 7 : 2;
        if (values == null || values.length != expected || java.util.Arrays.stream(values).anyMatch(v -> v < 0)) {
            throw AdminReads.unavailable();
        }
        return values;
    }

    /** 任一服务不可用返回 503，不把缺失计数当作零。 */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public Overview overview(BusinessActor actor) {
        var data = reads.collect(actor, List.of("property", "promotion", "trade"), this::counts);
        long[] local = data.get("user");
        long[] p = data.get("property");
        long[] c = data.get("promotion");
        long[] t = data.get("trade");
        return new Overview(local[0], local[1], p[0], local[2], t[0], t[1], t[2], t[3],
                local[3], p[1], c[0], c[1], t[4], t[5], t[6], Instant.now());
    }

    private static final String ACCOUNT_FIELDS = """
            u.id,u.username,u.enabled,u.created_at,
            (SELECT GROUP_CONCAT(r.role ORDER BY r.role) FROM user_role r WHERE r.user_id=u.id) granted_roles,
            COALESCE((SELECT MAX(e.id) FROM operation_event e WHERE e.subject_type='ACCOUNT' AND e.subject_id=u.id),0) revision
            """;
    private static final String ACCOUNT_FIELDS_PG = """
            u.id,u.username,u.enabled,u.created_at,
            (SELECT string_agg(r.role,',' ORDER BY r.role) FROM user_role r WHERE r.user_id=u.id) granted_roles,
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
        return page((db.postgres() ? ACCOUNT_FIELDS_PG : ACCOUNT_FIELDS), from, "u.id", bind, page, size, this::account);
    }

    /** 对同一账号串行办理。审核版本来自只追加的审计记录，同一决定重复提交不会重复产生审计。 */
    @Transactional
    public Account decide(BusinessActor actor, long id, AccountDecision decision) {
        actor.require("ADMIN");
        if (actor.userId() == id) throw forbidden();
        Row locked = db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE", positive(id));
        if (locked == null) throw missing();
        Account current = account(db.one("SELECT " + (db.postgres() ? ACCOUNT_FIELDS_PG : ACCOUNT_FIELDS) + " FROM app_user u WHERE u.id=?", id));
        if (current.roles().contains("ADMIN")) throw forbidden();
        if (decision.reason().strip().length() < 5) throw bad("请填写至少 5 字的处理依据");
        if (current.enabled() == decision.enabled()) return current;
        if (decision.revision() != current.revision()) throw conflict("账号状态已更新，请刷新后核对");
        db.update("UPDATE app_user SET enabled=? WHERE id=?", decision.enabled(), id);
        long revision = audit.audit(actor, "ACCOUNT", id, decision.enabled() ? "ENABLE" : "DISABLE", decision.reason().strip());
        // Redis 许可缺失或写入失败时回滚 MySQL。若后续提交失败，最多要求该账号重新登录。
        sessions.revokeAll(id);
        profiles.changed(id);
        return new Account(id, current.username(), current.roles(), decision.enabled(), current.createdAt(), revision);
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
