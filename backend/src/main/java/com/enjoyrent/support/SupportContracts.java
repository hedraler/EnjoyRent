package com.enjoyrent.support;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
/** 通知、咨询、收藏与运营申诉的数据契约，负责定义有界文本和只读处理结果。业务对象归属及消息接收人由后端核实，私有证据不进入公开内容。 */
public final class SupportContracts {
    /** 禁止实例化契约容器。 */
    private SupportContracts(){}
    /** 本人可编辑的展示资料，不含登录凭证、审核身份或角色授权。 */
    public record Profile(@NotBlank @Size(max=40) String displayName,@NotNull @Size(max=500) String bio){}
    /** 创建咨询的公开业务上下文，USER表示启用用户主页，其余接收人从公开房源或帖子推导。 */
    public record Contact(@Pattern(regexp="PROPERTY|POST|USER|COOPERATION") @NotNull String contextType,@Positive long contextId){}
    public record Context(@NotNull @Pattern(regexp="PROPERTY|POST|COOPERATION") String type, @Positive long id) {}
    public record Participant(long userId, ChatScope chatScope, boolean hasCreatorRole, boolean hasOwnerRole) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("context")
    public record Send(@NotBlank @Size(max=1000) String body, @NotNull UUID requestId) {}
    public record Conversation(long id,long otherUserId,String contextType,long contextId,String otherDisplayName,
            String lastMessage,Instant lastMessageAt,Participant self,Participant other,List<Context> contexts,boolean unread) {
        public Conversation(long id,long otherUserId,String type,long sourceId) {
            this(id,otherUserId,type,sourceId,null,null,null,null,null,List.of(),false);
        }
    }
    /** 分享卡片只包含当前仍公开的帖子摘要；不可用时隐藏原正文、照片和作者信息。 */
    public record SharedPost(long postId,boolean available,String title,String body,Long photoFileId,
                             Long authorUserId,String authorUsername){}
    /** 会话消息区分文字与帖子分享，原有文字调用保持兼容，卡片由服务端构造。 */
    public record Message(long id,long senderUserId,String body,Instant createdAt,String kind,SharedPost sharedPost,Context context){
        public Message(long id,long sender,String body,Instant at,String kind,SharedPost card){this(id,sender,body,at,kind,card,null);}
        /** 原有文字消息不携带帖子卡片。 */
        public Message(long id,long senderUserId,String body,Instant createdAt){this(id,senderUserId,body,createdAt,"TEXT",null);}
    }
    /** 本人站内通知，记录原业务对象及已读时刻。 */
    public record Notice(long id,String title,String subjectType,long subjectId,Instant readAt,Instant createdAt){}
    /** 内容举报或业务申诉，证据必须是本人上传的私有业务凭证。 */
    public record Report(@NotNull @Pattern(regexp="POST|BOOKING|INTENT|REWARD") String subjectType,@Positive long subjectId,@NotBlank @Size(min=10,max=1000) String reason,@NotNull @Size(max=3) List<@NotNull @Positive Long> evidenceFileIds){}
    /** 管理员保存独立核查结论，不通过此接口直接修改资金。 */
    public record Resolve(@Min(0) long version,@NotBlank @Size(min=10,max=1000) String resolution){}
    /** 运营申诉私有视图，仅本人和管理员可读。 */
    public record Case(long id,long reporterUserId,String subjectType,long subjectId,String reason,List<Long> evidenceFileIds,String status,long version,String resolution,Instant createdAt){}
    /** 管理员操作历史，不包含Token、密码或文件存储键。 */
    public record Event(long id,Long actorUserId,String actorKind,String subjectType,long subjectId,String action,String detail,Instant createdAt){}
    /** 独立预约款历史，保持与推广钱包分开呈现。 */
    public record Deposit(long id,long bookingId,String kind,long amountFen,String reason,Instant createdAt){}
}
