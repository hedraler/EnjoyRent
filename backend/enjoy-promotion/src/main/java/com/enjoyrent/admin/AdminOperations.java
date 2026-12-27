package com.enjoyrent.admin;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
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
    private final ObjectMapper json;
    /** 供管理员核对社区正文、照片、推广归属与可见性。隐藏的帖子附最近一次隐藏依据。 */
    public record ModeratedPost(long id, long authorUserId, String author, String title, String body,
                                List<Long> photoFileIds, Long cooperationId, String status,
                                long version, Instant createdAt, String hiddenReason) {}

    /** 列出出租单元、合作双方和两项独立报价。到场与成交金额均以分为单位。 */
    public record Partnership(long id, long propertyId, long unitId, long ownerUserId, String owner,
                              long creatorUserId, String creator, long arrivalFen, long dealFen,
                              String status, Instant expiresAt, Instant createdAt, String reason) {}

    /** 按状态、帖子和合作编号筛选内容，仅为已隐藏的帖子读取最近一次隐藏记录。 */
    public PageResult<ModeratedPost> posts(BusinessActor actor, String status, Long id, Long cooperationId, int page, int size) {
        actor.require("ADMIN");
        if (!Set.of("", "PUBLIC", "HIDDEN").contains(status)) throw bad("帖子状态无效");
        String from = " FROM community_post p JOIN author_card u ON u.id=p.author_user_id WHERE 1=1";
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
        String effective = "CASE WHEN c.status IN ('PENDING','ACTIVE') AND c.expires_at<=CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE c.status END";
        String from = """
                 FROM cooperation c JOIN unit_card u ON u.id=c.unit_id
                 JOIN author_card o ON o.id=c.owner_user_id JOIN author_card a ON a.id=c.creator_user_id WHERE 1=1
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
