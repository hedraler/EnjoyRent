package com.enjoyrent.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
/** 通知、咨询、收藏与运营申诉的数据契约，负责定义有界文本和只读处理结果。业务对象归属及消息接收人由后端核实，私有证据不进入公开内容。 */
public final class SupportContracts {
    /** 禁止实例化契约容器。 */
    private SupportContracts(){}
    /** 创建咨询的公开业务上下文，USER表示启用用户主页，其余接收人从公开房源或帖子推导。 */
    public record Contact(@Pattern(regexp="PROPERTY|POST|USER|COOPERATION") @NotNull String contextType,@Positive long contextId){}
    /** 标识会话关联的房源、帖子或合作记录，供双方追溯咨询来源。 */
    public record Context(@NotNull @Pattern(regexp="PROPERTY|POST|COOPERATION") String type, @Positive long id) {}
    /** 描述参与者的账号与本次会话身份，另列出该账号是否拥有创作者和房东角色。 */
    public record Participant(long userId, ChatScope chatScope, boolean hasCreatorRole, boolean hasOwnerRole) {}
    /** 提交文字内容和用于防止重复发送的请求编号。服务端忽略客户端附带的业务来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("context")
    public record Send(@NotBlank @Size(max=1000) String body, @NotNull UUID requestId) {}
    /** 展示会话双方的身份、最近一条消息和未读状态。详情还包括已关联的业务来源。 */
    public record Conversation(long id,long otherUserId,String contextType,long contextId,String otherDisplayName,
            String lastMessage,Instant lastMessageAt,Participant self,Participant other,List<Context> contexts,boolean unread) {
        /** 仅用会话、对方账号和来源编号构造简要结果，关联列表默认为空，未读标记默认为否。 */
        public Conversation(long id,long otherUserId,String type,long sourceId) {
            this(id,otherUserId,type,sourceId,null,null,null,null,null,List.of(),false);
        }
    }
    /** 分享卡片只包含当前仍公开的帖子摘要；不可用时隐藏原正文、照片和作者信息。 */
    public record SharedPost(long postId,boolean available,String title,String body,Long photoFileId,
                             Long authorUserId,String authorUsername){}
    /** 会话消息区分文字与帖子分享，原有文字调用保持兼容，卡片由服务端构造。 */
    public record Message(long id,long senderUserId,String body,Instant createdAt,String kind,SharedPost sharedPost,Context context){
        /** 构造未指定业务来源的文字或帖子分享消息。 */
        public Message(long id,long sender,String body,Instant at,String kind,SharedPost card){this(id,sender,body,at,kind,card,null);}
        /** 原有文字消息不携带帖子卡片。 */
        public Message(long id,long senderUserId,String body,Instant createdAt){this(id,senderUserId,body,createdAt,"TEXT",null);}
    }
    /** 本人站内通知，记录原业务对象及已读时刻。 */
    public record Notice(long id,String title,String subjectType,long subjectId,Instant readAt,Instant createdAt){}
}
