package com.enjoyrent.support.notice;

import com.enjoyrent.common.business.BusinessStore;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase4.enabled",havingValue="true")
public class NoticeBackfill implements ApplicationRunner {
    private final BusinessStore db;
    private final TransactionTemplate transactions;

    @Override public void run(ApplicationArguments arguments) {
        while (Boolean.TRUE.equals(transactions.execute(status -> fillBatch()))) {
            // Commit the page and the cursor together so a second node or a restart can resume.
        }
    }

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
