package com.enjoyrent.support.share;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

/** 分享收件人、幂等批次及结果契约；请求不接受自定义消息卡片或其他账号的会话归属。 */
public final class PostShareContracts {
    /** 禁止实例化契约容器。 */
    private PostShareContracts(){}
    /** 当前工作区按最近消息排序的会话，账号名用于头像和用户名展示。 */
    public record Recipient(long userId,String username,String displayName,long conversationId,Instant lastMessageAt,com.enjoyrent.support.ChatScope chatScope){
        public Recipient(long id,String name,String display,long conv,Instant at){this(id,name,display,conv,at,com.enjoyrent.support.ChatScope.PERSONAL);}
    }
    /** 选择目标会话，卡片所分享的帖子由请求路径确定。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("context")
    public record Share(@NotEmpty @Size(max=50) List<@NotNull @Positive Long> conversationIds,
                        @NotNull @Size(max=1000) String note,@NotNull UUID requestId) {}
    /** 单个接收者的持久化消息ID，未写附言时文字消息ID为空。 */
    public record Delivery(long userId,long conversationId,long postMessageId,Long noteMessageId){}
    /** 已提交的分享结果，同一请求UUID重试返回原批次结果。 */
    public record Result(UUID requestId,List<Delivery> recipients){}
}
