package com.enjoyrent.support.notice;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import static com.enjoyrent.common.business.BusinessRules.*;

@Service @RequiredArgsConstructor @Transactional(readOnly=true)
public class BusinessNoticeService {
    private final BusinessStore db;
    private final InternalClient client;
    private static final String SNAPSHOT_FROM = " FROM business_notice_entry n WHERE n.user_id=? ";
    private static final String SNAPSHOT_COLUMNS = "SELECT n.notice_id id,n.subject_type,n.subject_id,n.created_at,n.read_at,n.display_title,n.display_intro,n.audience";

    /** 两行通知单元。工作台提醒省略交易类型、房源和业务编号。 */
    public record Notice(long id, String title, String intro, String kind, String workspace, Instant createdAt,
                         Instant readAt, @com.fasterxml.jackson.annotation.JsonInclude(
                                 com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long caseId) {
        /** 创建不关联工单的普通通知或工作台提醒，省略工单编号。 */
        public Notice(long id,String title,String intro,String kind,String workspace,Instant createdAt,Instant readAt) {
            this(id,title,intro,kind,workspace,createdAt,readAt,null);
        }
    }
    /** 当前筛选的分页结果及完整收件箱的未读总数。 */
    public record Inbox(List<Notice> items, int page, int size, long total, long unreadTotal) {}
    /** 工作台通知保留原业务引用，用于房东打开对应报价、预约或合同。 */
    public record OwnerNotice(long id, String title, String kind, long recordId, Long bookingId,
                              Long contractId, String action, Instant createdAt, Instant readAt) {}
    /** 房东在该笔交易中实际收到的通知及其未读总数。 */
    public record OwnerInbox(PageResult<OwnerNotice> notices, long unreadTotal) {}
    public static long countUnread(BusinessStore db, long userId, boolean snapshots) {
        return db.count("SELECT COUNT(*)" + SNAPSHOT_FROM + " AND n.read_at IS NULL", userId);
    }

    /** 仅在独立房东工作台披露记录编号，同一账号的创作者及租客来信不进入该收件箱。 */
    public OwnerInbox ownerInbox(BusinessActor actor, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        String from=SNAPSHOT_FROM+" AND n.audience='OWNER'";
        var counts=db.one("SELECT COUNT(*) total,COUNT(CASE WHEN n.read_at IS NULL THEN 1 END) unread_total"+from,actor.userId());
        String select="SELECT n.notice_id id,n.title,n.subject_type,n.subject_id,n.created_at,n.read_at,n.action,n.booking_id,n.contract_id"+from;
        var rows = db.list(select + pageOrder(),
                actor.userId(), size, (page - 1) * size).stream().map(r -> new OwnerNotice(r.number("id"),r.text("title"),
                    r.text("subject_type"),r.number("subject_id"),r.nullable("booking_id"),r.nullable("contract_id"),
                    r.text("action"),r.time("created_at"),r.time("read_at"))).toList();
        return new OwnerInbox(new PageResult<>(rows, page, size, counts.number("total")), counts.number("unread_total"));
    }

    /** 在同一事务快照内读取业务列表和计数，旧通知可由其关联记录识别接收身份。 */
    public Inbox inbox(BusinessActor actor, int page, int size, boolean onlyUnread) {
        PageResult.validate(page, size);
        var counts = db.one("SELECT COUNT(*) total,COUNT(CASE WHEN n.read_at IS NULL THEN 1 END) unread_total" + SNAPSHOT_FROM, actor.userId());
        long unread = counts.number("unread_total");
        String filter = onlyUnread ? " AND n.read_at IS NULL" : "";
        String select=SNAPSHOT_COLUMNS+SNAPSHOT_FROM;
        var items = db.list(select + filter + pageOrder(),
                actor.userId(), size, (page - 1) * size).stream().map(this::snapshot).toList();
        return new Inbox(items, page, size, onlyUnread ? unread : counts.number("total"), unread);
    }

    public JsonNode detail(long id, BusinessActor actor) {
        var row=db.one("""
            SELECT n.event_id,s.subject_type,s.subject_id,s.action
            FROM notification n JOIN business_notice_entry s ON s.notice_id=n.id AND s.user_id=n.user_id
            WHERE n.id=? AND n.user_id=? AND s.audience='TENANT'
            """,id,actor.userId());
        if(row==null)throw missing();
        var key=new Display.LetterKey(id,row.text("subject_type"),row.number("subject_id"),row.nullable("event_id"),row.text("action"));
        var detail=client.call("trade","/internal/letters/detail",key,tools.jackson.databind.node.ObjectNode.class);
        detail.putPOJO("notice",snapshot(db.one(SNAPSHOT_COLUMNS+SNAPSHOT_FROM+" AND n.notice_id=?",actor.userId(),id)));
        return detail;
    }
    private String pageOrder() {
        return " ORDER BY n.created_at DESC,"+"n.notice_id"+" DESC LIMIT ? OFFSET ?";
    }

    /** 将收件箱快照转换为通知摘要。工单保留本人查看入口，房东与创作者收到前往对应工作台的提示。 */
    private Notice snapshot(Row row) {
        if (row==null) throw missing();
        if ("CASE".equals(row.text("subject_type"))) return caseNotice(row);
        String workspace=switch(row.text("audience")) {
            case "OWNER","OWNER_HINT" -> "房东工作台";
            case "CREATOR" -> "创作者工作台";
            default -> null;
        };
        return new Notice(row.number("id"),row.text("display_title"),row.text("display_intro"),
                workspace==null?row.text("subject_type"):"WORKSPACE",workspace,row.time("created_at"),row.time("read_at"));
    }

    /** 只携带工单编号，具体内容由本人专用接口复核提交人后读取。 */
    private Notice caseNotice(Row row) {
        return new Notice(row.number("id"),"举报与申诉已有处理结论","查看处理结果和原提交记录",
                "CASE",null,row.time("created_at"),row.time("read_at"),row.number("subject_id"));
    }
}
