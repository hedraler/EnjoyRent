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
    /** 创建咨询的公开业务上下文，接收人由服务器从房源或帖子推导。 */
    public record Contact(@Pattern(regexp="PROPERTY|POST") @NotNull String contextType,@Positive long contextId){}
    /** 咨询消息输入，同一UUID重复发送只保留一条。 */
    public record Send(@NotBlank @Size(max=1000) String body,@NotNull UUID requestId){}
    /** 仅参与双方可读的咨询会话，摘要只包含对方公开昵称和本会话内最近留言。 */
    public record Conversation(long id,long otherUserId,String contextType,long contextId,
                               String otherDisplayName,String lastMessage,Instant lastMessageAt){
        /** 无会话摘要时仍保留原有上下文契约，兼容会话创建及既有调用者。 */
        public Conversation(long id,long otherUserId,String contextType,long contextId){
            this(id,otherUserId,contextType,contextId,null,null,null);
        }
    }
    /** 纯文字咨询消息，不执行HTML或附件脚本。 */
    public record Message(long id,long senderUserId,String body,Instant createdAt){}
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
