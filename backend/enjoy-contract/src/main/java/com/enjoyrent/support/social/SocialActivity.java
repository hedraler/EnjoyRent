package com.enjoyrent.support.social;

import java.util.LinkedHashSet;
import java.util.Set;

/** 只记录互动发生时的业务引用和参与人，正文、图片和关系状态在收件箱读取时复核。 */
public record SocialActivity(Action action, boolean added, long actorId, long recipientId,
                             Long propertyId, Long commentId, Long replyAuthorId) {
    public enum Action { LIKE, FAVORITE, COMMENT, FOLLOW }

    Set<Long> recipients() {
        if (!added) return Set.of();
        Set<Long> users = new LinkedHashSet<>();
        users.add(recipientId);
        if (replyAuthorId != null) users.add(replyAuthorId);
        users.remove(actorId);
        return users;
    }
}
