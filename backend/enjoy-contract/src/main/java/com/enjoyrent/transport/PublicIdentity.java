package com.enjoyrent.transport;

import java.time.Instant;
import java.util.List;

/** 仅含在公开主页和角色标签中使用的字段。 */
public record PublicIdentity(long userId,String username,String displayName,String bio,Long avatarFileId,
                             boolean enabled,List<String> roles,Instant joinedAt,long revision) {
    public record Page(long after,int limit) {}
    public record Attachment(List<Long> ids,long owner,String purpose) {}
    public record Owner(long userId,Long verifiedId) {}
}
