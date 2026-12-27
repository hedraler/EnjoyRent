package com.enjoyrent.support;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.SupportContracts.Context;
import static com.enjoyrent.common.business.BusinessRules.missing;

public final class ChatAccess {
    private ChatAccess() {}
    public static final String MEMBER = " ((c.user_low=? AND c.low_scope=?) OR (c.user_high=? AND c.high_scope=?)) ";
    public static String unread(boolean asynchronous) {
        String delivered="EXISTS(SELECT 1 FROM notification n WHERE n.user_id=viewer.me AND n.subject_type='CONVERSATION' AND n.subject_id=c.id AND n.read_at IS NULL)";
        if (!asynchronous) return delivered;
        return delivered + """
                OR EXISTS(SELECT 1 FROM consultation_message m
                  LEFT JOIN chat_read_cursor r ON r.conversation_id=m.conversation_id AND r.user_id=viewer.me
                  LEFT JOIN notification n ON n.user_id=viewer.me AND n.subject_type='CONVERSATION' AND n.source_message_id=m.id
                  WHERE m.conversation_id=c.id AND m.async_notice AND m.sender_user_id<>viewer.me
                    AND m.id>COALESCE(r.message_id,0) AND n.id IS NULL)
                """;
    }
    public static final String ID = " c.id=(SELECT COALESCE(entry.merged_into_id,entry.id) FROM conversation entry WHERE entry.id=?) ";

    public static Row member(BusinessStore db, long id, BusinessActor actor, ChatScope scope, boolean lock) {
        scope.authorize(actor);
        Row c = db.one("SELECT c.* FROM conversation c WHERE " + ID + " AND " + MEMBER + (lock ? " FOR UPDATE" : ""),
                id,actor.userId(),scope.name(),actor.userId(),scope.name());
        if (c == null) throw missing();
        return c;
    }

    public static long other(Row c, long user) {
        return c.number("user_low") == user ? c.number("user_high") : c.number("user_low");
    }

    public static ChatScope scopeOf(Row c, long user) {
        return ChatScope.valueOf(c.text(c.number("user_low") == user ? "low_scope" : "high_scope"));
    }

    public static void attach(BusinessStore db, long id, Context context) {
        db.update((db.postgres()
                ? "INSERT INTO conversation_context(conversation_id,context_type,context_id) VALUES(?,?,?) ON CONFLICT(conversation_id,context_type,context_id) DO NOTHING"
                : "INSERT INTO conversation_context(conversation_id,context_type,context_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE context_id=context_id"),
                id,context.type(),context.id());
    }
}
