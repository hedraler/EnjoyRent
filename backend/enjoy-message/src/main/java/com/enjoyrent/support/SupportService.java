package com.enjoyrent.support;

import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.transport.Display;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.support.share.PostShareCards;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Function;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 站内信、会话和私信，写入及读游标只使用本库。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class SupportService {
    private final BusinessStore db;
    private final com.enjoyrent.transport.InternalClient client;
    private final PostShareCards cards;
    private final ApplicationEventPublisher events;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean distributedChat;
    /** 默认以个人身份分页查询本人收到的通知。 */
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size) {return notices(actor,page,size,ChatScope.PERSONAL);}
    /** 根据会话身份选择默认通知范围，房东查询房东工作台，其余身份查询租客通知。 */
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size,ChatScope scope) {
        return notices(actor,page,size,scope,scope==ChatScope.OWNER?"OWNER":"TENANT");
    }
    private static final String SNAPSHOT_NOTICE_SCOPE="""
            FROM notification n LEFT JOIN business_notice_entry s ON s.notice_id=n.id
            WHERE n.user_id=? AND (
               (n.subject_type='CONVERSATION' AND EXISTS(SELECT 1 FROM conversation c WHERE c.id=n.subject_id AND
            """+ChatAccess.MEMBER+"""
               )) OR (s.notice_id IS NOT NULL AND (?='TENANT' OR s.audience=?))
               OR (?='TENANT' AND s.notice_id IS NULL AND n.subject_type NOT IN
                   ('BOOKING','INTENT','CONTRACT','RENT_BILL','COOPERATION','REWARD','CONVERSATION','OWNER_CHAT_HINT','CASE')))
            """;

    /** 按接收人和会话身份查询通知，列表与总数使用相同条件。启用通知快照时，租客端只显示房东和创作者工作台的通用提示，隐藏具体业务编号。 */
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size,ChatScope scope,String audience) {
        scope.authorize(actor);
        long me=actor.userId();
        {
            if (!"TENANT".equals(audience)) actor.require(audience);
            PageResult.validate(page,size);
            Object[] args={me,me,scope.name(),me,scope.name(),audience,audience,audience};
            List<Object> paged=new ArrayList<>(Arrays.asList(args)); paged.add(size); paged.add((page-1)*size);
            var rows=db.list("SELECT n.*,s.audience "+SNAPSHOT_NOTICE_SCOPE+" ORDER BY n.id DESC LIMIT ? OFFSET ?",paged.toArray());
            return new PageResult<>(rows.stream().map(r->{
                boolean masked="TENANT".equals(audience) && Set.of("OWNER","CREATOR").contains(Objects.toString(r.text("audience"),""));
                return new Notice(r.number("id"),masked?"您有一条工作台业务提示":r.text("title"),
                        masked?"WORKSPACE":r.text("subject_type"),masked?0:r.number("subject_id"),r.time("read_at"),r.time("created_at"));
            }).toList(),page,size,db.count("SELECT COUNT(*) "+SNAPSHOT_NOTICE_SCOPE,args));
        }
    }
    /** 默认以个人身份标记本人收到的通知为已读。 */
    public void read(long id,BusinessActor actor) { read(id,actor,ChatScope.PERSONAL); }
    /** 按会话身份选择房东或租客通知范围，再标记指定通知为已读。 */
    public void read(long id,BusinessActor actor,ChatScope scope) {
        read(id,actor,scope,scope==ChatScope.OWNER?"OWNER":"TENANT");
    }
    /** 锁定当前身份可见的通知。仅当会话通知首次变为已读时，才发布会话已读事件。 */
    public void read(long id,BusinessActor actor,ChatScope scope,String audience) {
        scope.authorize(actor);
        long me=actor.userId();
        if (!"TENANT".equals(audience)) actor.require(audience);
        Row row=db.one("SELECT n.* "+SNAPSHOT_NOTICE_SCOPE+" AND n.id=? FOR UPDATE",
                me,me,scope.name(),me,scope.name(),audience,audience,audience,id);
        if(row==null) throw missing();
        if(db.update("UPDATE notification SET read_at=CURRENT_TIMESTAMP(3) WHERE id=? AND read_at IS NULL",id)>0
                && "CONVERSATION".equals(row.text("subject_type")))
            events.publishEvent(ConversationChanged.read(row.number("subject_id"),me,scope));
    }
    /** 默认以个人身份从指定入口发起咨询。 */
    public Conversation contact(Contact input, BusinessActor actor) { return contact(input, actor, ChatScope.PERSONAL); }

    /** 从用户主页、帖子、房源或合作记录确定咨询对象，拒绝向本人发起咨询。按双方账号及会话身份复用或创建会话，并关联本次业务来源。 */
    public Conversation contact(Contact input, BusinessActor actor, ChatScope scope) {
        scope.authorize(actor);
        long other;
        ChatScope peer = ChatScope.PERSONAL;
        switch (input.contextType()) {
            case "USER" -> {
                Row target = db.one("SELECT id FROM member_card WHERE id=? AND enabled=TRUE",input.contextId());
                if (target == null) throw missing();
                other = target.number("id");
            }
            case "POST" -> other = cards.require(input.contextId()).authorUserId();
            case "PROPERTY" -> {
                if (scope != ChatScope.PERSONAL) throw forbidden();
                other=client.call("property","/internal/homes/host",input.contextId(),Long.class);
                peer = ChatScope.OWNER;
            }
            case "COOPERATION" -> {
                var co=client.call("promotion","/internal/cooperation/parties",input.contextId(),Display.Parties.class);
                if (scope == ChatScope.OWNER && co.owner() == actor.userId())
                    other = co.creator();
                else if (scope == ChatScope.PERSONAL && co.creator() == actor.userId()) {
                    actor.require("CREATOR");
                    other = co.owner();
                    peer = ChatScope.OWNER;
                } else throw missing();
            }
            default -> throw bad("会话类型不合法");
        }
        long me = actor.userId();
        if (other == me) throw bad("不能向本人发起咨询");
        long low = Math.min(me,other), high = Math.max(me,other);
        String ls = (me == low ? scope : peer).name(), hs = (me == high ? scope : peer).name();
        String find = "SELECT id FROM conversation WHERE user_low=? AND low_scope=? AND user_high=? AND high_scope=?";
        Row match = db.one(find,low,ls,high,hs);
        if (match == null) {
            db.update((db.postgres() ? """
                    INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,?,?,?)
                    ON CONFLICT(user_low,low_scope,user_high,high_scope) DO NOTHING
                    """ : """
                    INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,?,?,?)
                    ON DUPLICATE KEY UPDATE id=id
                    """),low,ls,high,hs);
            match = db.one(find,low,ls,high,hs);
            events.publishEvent(new ConversationChanged(match.number("id"),me,scope,other,peer,null,null,"CONVERSATION_CREATED"));
        }
        long id = match.number("id");
        Context source = "USER".equals(input.contextType()) ? null : new Context(input.contextType(),input.contextId());
        if (source != null) ChatAccess.attach(db,id,source);
        return summary(summaryRow(id,actor,scope),actor,true,source);
    }

    private static final String CHAT_SUMMARY = """
            SELECT c.*, u.display_name other_display_name,
                m.body last_message,m.created_at last_message_at,m.context_type,m.context_id,
                (SELECT owner_role FROM member_card WHERE id=c.user_low) low_owner,
                (SELECT owner_role FROM member_card WHERE id=c.user_high) high_owner,
                (SELECT creator_role FROM member_card WHERE id=c.user_low) low_creator,
                (SELECT creator_role FROM member_card WHERE id=c.user_high) high_creator,
                (%s) unread
            FROM conversation c CROSS JOIN (SELECT %s me) viewer JOIN member_card u ON u.id=CASE WHEN c.user_low=? THEN c.user_high ELSE c.user_low END

            LEFT JOIN consultation_message m ON m.id=(SELECT MAX(recent.id) FROM consultation_message recent WHERE recent.conversation_id=c.id)
            """;
    /** 校验当前身份及会话成员资格，读取双方角色、最近一条消息和未读标记。 */
    private Row summaryRow(long id,BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        long me = actor.userId();
        Row row = db.one(CHAT_SUMMARY.formatted(ChatAccess.unread(distributedChat),db.sql("?","CAST(? AS bigint)"))+" WHERE "+ChatAccess.ID+" AND "+ChatAccess.MEMBER,
                me,me,id,me,scope.name(),me,scope.name());
        if (row == null) throw missing();
        return row;
    }
    /** 根据账号排序确定的列前缀，提取一方的账号、会话身份及所持角色。 */
    private Participant party(Row c,String end) {
        return new Participant(c.number("user_"+end),ChatScope.valueOf(c.text(end+"_scope")),
                c.number(end+"_creator") != 0,c.number(end+"_owner") != 0);
    }
    /** 按当前用户区分会话双方，优先显示本次进入会话的业务来源。仅在查询详情时加载所有关联来源。 */
    private Conversation summary(Row row,BusinessActor actor,boolean detail,Context entered) {
        boolean low = row.number("user_low")==actor.userId();
        Participant me=party(row,low?"low":"high"), other=party(row,low?"high":"low");
        long id=row.number("id");
        var contexts = detail ? db.list("SELECT context_type,context_id FROM conversation_context WHERE conversation_id=? ORDER BY context_type,context_id",id)
                .stream().map(this::source).toList() : List.<Context>of();
        Context context=entered==null ? source(row) : entered;
        return new Conversation(id,other.userId(),context==null?"USER":context.type(),context==null?0:context.id(),
                row.text("other_display_name"),row.text("last_message"),row.time("last_message_at"),me,other,contexts,row.number("unread")!=0);
    }
    /** 提取消息关联的业务类型和编号，未记录来源时返回空值。 */
    private Context source(Row row) {
        return row.text("context_type")==null ? null : new Context(row.text("context_type"),row.number("context_id"));
    }
    /** 默认以个人身份查询本人参与的会话详情。 */
    @Transactional(readOnly=true)
    public Conversation conversationDetail(long id,BusinessActor actor) {return conversationDetail(id,actor,ChatScope.PERSONAL);}
    /** 校验指定身份的成员资格，返回会话摘要及全部关联来源。 */
    @Transactional(readOnly=true)
    public Conversation conversationDetail(long id,BusinessActor actor,ChatScope scope) {
        return summary(summaryRow(id,actor,scope),actor,true,null);
    }
    /** 默认以个人身份分页查询本人参与的会话。 */
    @Transactional(readOnly=true)
    public PageResult<Conversation> conversations(BusinessActor actor,int page,int size) {return conversations(actor,page,size,ChatScope.PERSONAL);}
    /** 按最近消息时间倒序列出当前身份参与的会话，列表和总数使用相同的成员条件。 */
    @Transactional(readOnly=true)
    public PageResult<Conversation> conversations(BusinessActor actor,int page,int size,ChatScope scope) {
        PageResult.validate(page,size);
        scope.authorize(actor);
        long me=actor.userId();
        String filter=" WHERE "+ChatAccess.MEMBER;
        var rows=db.list(CHAT_SUMMARY.formatted(ChatAccess.unread(distributedChat),db.sql("?","CAST(? AS bigint)"))+filter+" ORDER BY m.created_at DESC,m.id DESC,c.id DESC LIMIT ? OFFSET ?",
                me,me,me,scope.name(),me,scope.name(),size,(page-1)*size);
        return new PageResult<>(rows.stream().map(r->summary(r,actor,false,null)).toList(),page,size,
                db.count("SELECT COUNT(*) FROM conversation c"+filter,me,scope.name(),me,scope.name()));
    }

    /** 默认以个人身份分页读取会话消息。 */
    @Transactional(readOnly=true)
    public PageResult<Message> messages(long id,BusinessActor actor,int page,int size) {return messages(id,actor,page,size,ChatScope.PERSONAL);}
    /** 核实成员身份后按消息编号倒序分页，分享卡片按帖子当前的公开状态展示。 */
    @Transactional(readOnly=true)
    public PageResult<Message> messages(long id,BusinessActor actor,int page,int size,ChatScope scope) {
        PageResult.validate(page,size);
        long target=ChatAccess.member(db,id,actor,scope,false).number("id");
        var rows=db.list(PostShareCards.MESSAGE_SELECT+"WHERE m.conversation_id=? ORDER BY m.id DESC LIMIT ? OFFSET ?",
                target,size,(page-1)*size);
        var shared=cards.visible(rows.stream().map(r->r.nullable("post_id")).filter(Objects::nonNull).distinct().toList());
        return new PageResult<>(rows.stream().map(row->message(row,shared)).toList(),page,size,
                db.count("SELECT COUNT(*) FROM consultation_message WHERE conversation_id=?",target));
    }
    /** 默认以个人身份向指定会话发送文字消息。 */
    public Message send(long id,Send input,BusinessActor actor) {return send(id,input,actor,ChatScope.PERSONAL);}
    /**
     * 锁定会话并按发送人和请求编号识别重试。
     * 仅当会话与去除首尾空格后的文字一致且原消息不是分享卡片时才复用结果，新消息入库后发布会话变更事件。
     */
    public Message send(long id,Send input,BusinessActor actor,ChatScope scope) {
        Row c=ChatAccess.member(db,id,actor,scope,true);
        long target=c.number("id");
        Row prior=db.one("SELECT * FROM consultation_message WHERE sender_user_id=? AND request_id=?",actor.userId(),input.requestId().toString());
        if(prior!=null) {
            if(prior.number("conversation_id")!=target || !prior.text("body").equals(input.body().trim())
                || db.one("SELECT post_id FROM message_post_share WHERE message_id=?",prior.number("id"))!=null)
                throw conflict("同一消息标识不能复用不同内容");
            return message(prior);
        }
        long mid=db.insert("INSERT INTO consultation_message(conversation_id,sender_user_id,body,request_id) VALUES(?,?,?,?)",
                target,actor.userId(),input.body().trim(),input.requestId().toString());
        long other=ChatAccess.other(c,actor.userId());
        if (!distributedChat)
            db.insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'收到新的咨询留言','CONVERSATION',?)",other,target);
        Message saved=message(db.one("SELECT * FROM consultation_message WHERE id=?",mid));
        events.publishEvent(new ConversationChanged(target,actor.userId(),scope,other,ChatAccess.scopeOf(c,other),input.requestId(),saved,"NEW_MESSAGE"));
        return saved;
    }
    /** 从主库还原跨节点通知。Redis 广播只携带标识，双方身份及分享可见性在接收节点重查。 */
    @Transactional(readOnly=true)
    public ConversationChanged pushEvent(String type,long conversation,long messageId,long reader) {
        Row c=db.one("SELECT * FROM conversation WHERE id=? AND legacy_only=FALSE",conversation);
        if (c==null) return null;
        long first=c.number("user_low"),second=c.number("user_high");
        ChatScope low=ChatAccess.scopeOf(c,first), high=ChatAccess.scopeOf(c,second);
        if ("OwnerChatHintStored".equals(type)) {
            if ((reader!=first && reader!=second) || ChatAccess.scopeOf(c,reader)!=ChatScope.OWNER) return null;
            return new ConversationChanged(conversation,reader,ChatScope.PERSONAL,reader,ChatScope.PERSONAL,null,null,"INBOX_UPDATED");
        }
        if ("ConversationRead".equals(type))
            return reader==first || reader==second ? ConversationChanged.read(conversation,reader,ChatAccess.scopeOf(c,reader)) : null;
        if ("ConversationCreated".equals(type))
            return new ConversationChanged(conversation,first,low,second,high,null,null,"CONVERSATION_CREATED");
        if (!"MessageStored".equals(type)) return null;
        Row m=db.one(PostShareCards.MESSAGE_SELECT+"WHERE m.id=? AND m.conversation_id=?",messageId,conversation);
        if (m==null || (m.number("sender_user_id")!=first && m.number("sender_user_id")!=second)) return null;
        return new ConversationChanged(conversation,first,low,second,high,UUID.fromString(m.text("request_id")),message(m),"NEW_MESSAGE");
    }
    /** 根据是否关联帖子组装文字或分享消息，卡片内容由分享组件按可见性筛选。 */
    private Message message(Row row) {
        Long id=row.nullable("post_id");
        return message(row,id==null?Map.of():cards.visible(List.of(id)));
    }

    private Message message(Row row,Map<Long,SharedPost> shared){
        Long postId=row.nullable("post_id");
        return new Message(row.number("id"),row.number("sender_user_id"),row.text("body"),row.time("created_at"),
                postId==null?"TEXT":"POST_SHARE",postId==null?null:shared.getOrDefault(postId,PostShareCards.hidden(postId)),source(row));
    }
}
