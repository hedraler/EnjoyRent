package com.enjoyrent.support;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.SupportContracts.Context;
import static com.enjoyrent.common.business.BusinessRules.missing;

public final class ChatAccess {
    private ChatAccess() {}
    public static final String MEMBER = " ((c.user_low=? AND c.low_scope=?) OR (c.user_high=? AND c.high_scope=?)) ";
    public static final String ID = " c.id=COALESCE((SELECT a.conversation_id FROM conversation_legacy_map a WHERE a.legacy_id=? AND a.resolution='VERIFIED'),?) ";

    public static Row member(BusinessStore db, long id, BusinessActor actor, ChatScope scope, boolean lock) {
        scope.authorize(actor);
        Row c = db.one("SELECT c.* FROM conversation c WHERE " + ID + " AND " + MEMBER + (lock ? " FOR UPDATE" : ""),
                id,id,actor.userId(),scope.name(),actor.userId(),scope.name());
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
        db.update("INSERT INTO conversation_context(conversation_id,context_type,context_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE context_id=context_id",
                id,context.type(),context.id());
    }
}
