package com.enjoyrent.support.notice;

import com.enjoyrent.common.business.BusinessStore;
import java.util.Collections;
import java.util.List;

/** 老版本的通知触发器不识别工单。只将已结案、收件人确为提交者的通知写入个人收件箱。 */
public final class CaseNoticeSnapshot {
    /** 禁止实例化仅提供工单通知补写操作的工具类。 */
    private CaseNoticeSnapshot() {}

    /** 按通知编号补写已结案工单提交人的收件箱快照，沿用原已读时间并保留已有记录。 */
    public static void store(BusinessStore db,List<Long> notices) {
        if(notices.isEmpty()) return;
        String ids=String.join(",",Collections.nCopies(notices.size(),"?"));
        db.update("""
                INSERT INTO business_notice_entry(notice_id,user_id,audience,action,created_at,title,subject_type,subject_id,read_at)
                SELECT n.id,n.user_id,'TENANT','RESOLVE',n.created_at,n.title,n.subject_type,n.subject_id,n.read_at
                FROM notification n JOIN support_case c ON c.id=n.subject_id AND c.reporter_user_id=n.user_id
                WHERE n.subject_type='CASE' AND c.status='CLOSED' AND n.id IN (%s)
                ON DUPLICATE KEY UPDATE notice_id=business_notice_entry.notice_id
                """.formatted(ids),notices.toArray());
    }
}
