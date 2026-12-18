package com.enjoyrent.support.notice;

import com.enjoyrent.common.business.BusinessStore;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 将历史业务通知分批补入个人收件箱，供启用消息快照的应用读取。主游标和当批数据一同提交，旧版主游标已完成时仍可独立补齐工单通知。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase4.enabled",havingValue="true")
public class NoticeBackfill implements ApplicationRunner {
    private final BusinessStore db;
    private final TransactionTemplate transactions;

    /** 启动时先按已存进度迁移历史通知，再以当时已结案工单的最大编号为上限补查遗漏。 */
    @Override public void run(ApplicationArguments arguments) {
        while (Boolean.TRUE.equals(transactions.execute(status -> fillBatch()))) {
            // Commit the page and the cursor together so a second node or a restart can resume.
        }
        // 旧主游标可能已完成。按已结案工单回查，避免重新扫描全部聊天及运营通知。
        long upper=db.count("SELECT COALESCE(MAX(id),0) FROM support_case WHERE status='CLOSED'");
        CaseCursor cursor=new CaseCursor(0,0);
        while (cursor!=null && upper>0) {
            var start=cursor;
            cursor=transactions.execute(status -> fillCases(start,upper));
        }
    }

    /** 用工单编号和原通知编号定位上一批末尾，避免同一工单的多条通知在分页时被跳过。 */
    private record CaseCursor(long caseId,long noticeId) {}

    /** 锁定共享进度行，按工单与通知编号补入最多五百条缺失的结案快照，末页返回空游标。 */
    private CaseCursor fillCases(CaseCursor after,long upper) {
        db.one("SELECT singleton FROM notice_backfill_progress WHERE singleton=1 FOR UPDATE");
        var page=db.list("""
                SELECT c.id case_id,n.id notice_id FROM support_case c
                STRAIGHT_JOIN notification n ON n.user_id=c.reporter_user_id AND n.subject_type='CASE' AND n.subject_id=c.id
                LEFT JOIN business_notice_entry b ON b.notice_id=n.id
                WHERE c.status='CLOSED' AND c.id<=? AND (c.id>? OR (c.id=? AND n.id>?)) AND b.notice_id IS NULL
                ORDER BY c.id,n.id LIMIT 500 FOR SHARE OF n
                """,upper,after.caseId(),after.caseId(),after.noticeId());
        CaseNoticeSnapshot.store(db,page.stream().map(r->r.number("notice_id")).toList());
        if(page.size()<500) return null;
        var last=page.getLast();
        return new CaseCursor(last.number("case_id"),last.number("notice_id"));
    }

    /** 在同一事务内锁定迁移进度、共享锁定原通知并写入一页快照，返回是否仍需推进主游标。 */
    private boolean fillBatch() {
        var cursor=db.one("SELECT * FROM notice_backfill_progress WHERE singleton=1 FOR UPDATE");
        long last=cursor.number("last_id"), high=cursor.number("upper_id");
        if (last>=high) return false;
        // Serialize a concurrent mark-read with the snapshot insert for the same source row.
        var page=db.list("SELECT id FROM notification WHERE id>? AND id<=? ORDER BY id LIMIT 500 FOR SHARE",last,high);
        long end=page.isEmpty()?high:page.getLast().number("id");
        db.update("""
                INSERT INTO business_notice_entry(notice_id,user_id,audience,action,booking_id,contract_id,home_title,created_at,title,subject_type,subject_id,read_at)
                SELECT notice_id,user_id,audience,action,booking_id,contract_id,home_title,created_at,title,subject_type,subject_id,read_at
                FROM business_notice_backfill WHERE notice_id>? AND notice_id<=?
                ON DUPLICATE KEY UPDATE notice_id=business_notice_entry.notice_id
                """,last,end);
        db.update("UPDATE notice_backfill_progress SET last_id=? WHERE singleton=1",end);
        return end<high;
    }
}
