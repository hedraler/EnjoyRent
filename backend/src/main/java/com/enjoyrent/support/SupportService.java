package com.enjoyrent.support;

import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.support.profile.MembershipAge;
import com.enjoyrent.support.notice.CaseNoticeSnapshot;
import com.enjoyrent.support.share.PostShareCards;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.ReviewQueue;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Function;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 运营与联系业务服务，负责站内通知、上下文文字咨询、帖子收藏、举报申诉及管理员审计查询。所有私有查询校验参与人，运营处理记录独立结论，不绕过预约、成交和账本状态机直接划款。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class SupportService {
    private final BusinessStore db;
    private final PromotionService promotion;
    private final BookingService bookings;
    private final LeaseService leases;
    private final FileReferenceValidator files;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean distributedChat;
    @Autowired(required=false)
    private PostRankEvents postRank;
    /** 本人读取展示资料，尚未设置时以登录名作为默认展示名。 */
    @Transactional(readOnly=true)
    public Profile profile(BusinessActor actor) {
        Row row=db.one("""
                SELECT u.id,u.username,u.created_at,COALESCE(p.display_name,u.username) display_name,
                       COALESCE(p.bio,'') bio,p.avatar_file_id,p.email,p.contact
                FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id WHERE u.id=?
                """,actor.userId());
        if(row==null) throw missing();
        var age=MembershipAge.at(row.time("created_at"),java.time.Instant.now());
        return new Profile(row.number("id"),row.text("username"),row.text("display_name"),row.text("bio"),
                row.nullable("avatar_file_id"),row.text("email"),row.text("contact"),age.joinedOn(),age.years());
    }
    /** 保存本人的展示名和简介，不能通过资料接口修改角色或实名核实记录。 */
    public Profile updateProfile(ProfileUpdate input,BusinessActor actor) {
        if(input.avatarFileId()!=null) files.require(input.avatarFileId(),actor.userId(),FilePurpose.PUBLIC_IMAGE);
        db.update("""
                INSERT INTO user_profile(user_id,display_name,bio,avatar_file_id,email,contact)
                VALUES(?,?,?,?,NULLIF(?,''),NULLIF(?,'')) AS incoming
                ON DUPLICATE KEY UPDATE display_name=incoming.display_name,bio=incoming.bio,
                  avatar_file_id=COALESCE(incoming.avatar_file_id,user_profile.avatar_file_id),
                  email=IF(? IS NULL,user_profile.email,incoming.email),
                  contact=IF(? IS NULL,user_profile.contact,incoming.contact)
                """,actor.userId(),input.displayName(),input.bio(),input.avatarFileId(),input.email(),input.contact(),
                input.email(),input.contact());
        return profile(actor);
    }
    // 聊天通知仅用于本身份的消息中心，通用通知列表也不得泄露或标读另一身份的会话。
    private static final String NOTICE_SCOPE = " FROM notification n WHERE n.user_id=? AND (n.subject_type<>'CASE' OR EXISTS "+
            "(SELECT 1 FROM support_case sc WHERE sc.id=n.subject_id AND sc.reporter_user_id=n.user_id AND sc.status='CLOSED')) "+
            "AND (n.subject_type<>'CONVERSATION' OR EXISTS "+
            "(SELECT 1 FROM conversation c WHERE c.id=n.subject_id AND "+ChatAccess.MEMBER+"))";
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
        if (distributedChat) {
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
        return page(NOTICE_SCOPE,new Object[]{me,me,scope.name(),me,scope.name()},page,size,
                r->new Notice(r.number("id"),r.text("title"),r.text("subject_type"),r.number("subject_id"),r.time("read_at"),r.time("created_at")));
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
        Row row=distributedChat ? db.one("SELECT n.* "+SNAPSHOT_NOTICE_SCOPE+" AND n.id=? FOR UPDATE",
                me,me,scope.name(),me,scope.name(),audience,audience,audience,id)
                : db.one("SELECT n.*"+NOTICE_SCOPE+" AND n.id=? FOR UPDATE",me,me,scope.name(),me,scope.name(),id);
        if(row==null) throw missing();
        if(db.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE id=? AND read_at IS NULL",id)>0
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
                Row target = db.one("SELECT id FROM app_user WHERE id=? AND enabled=TRUE",input.contextId());
                if (target == null) throw missing();
                other = target.number("id");
            }
            case "POST" -> other = promotion.detail(input.contextId()).authorUserId();
            case "PROPERTY" -> {
                if (scope != ChatScope.PERSONAL) throw forbidden();
                Row property = db.one("SELECT owner_user_id FROM rental_property WHERE id=? AND status='APPROVED' AND published=TRUE",input.contextId());
                if (property == null) throw missing();
                other = property.number("owner_user_id");
                peer = ChatScope.OWNER;
            }
            case "COOPERATION" -> {
                Row co = db.one("SELECT owner_user_id,creator_user_id FROM cooperation WHERE id=?",input.contextId());
                if (co == null) throw missing();
                if (scope == ChatScope.OWNER && co.number("owner_user_id") == actor.userId())
                    other = co.number("creator_user_id");
                else if (scope == ChatScope.PERSONAL && co.number("creator_user_id") == actor.userId()) {
                    actor.require("CREATOR");
                    other = co.number("owner_user_id");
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
            db.update("""
                    INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,?,?,?)
                    ON DUPLICATE KEY UPDATE id=id
                    """,low,ls,high,hs);
            match = db.one(find,low,ls,high,hs);
            events.publishEvent(new ConversationChanged(match.number("id"),me,scope,other,peer,null,null,"CONVERSATION_CREATED"));
        }
        long id = match.number("id");
        Context source = "USER".equals(input.contextType()) ? null : new Context(input.contextType(),input.contextId());
        if (source != null) ChatAccess.attach(db,id,source);
        return summary(summaryRow(id,actor,scope),actor,true,source);
    }

    private static final String CHAT_SUMMARY = """
            SELECT c.*, COALESCE(p.display_name,u.username) other_display_name,
                m.body last_message,m.created_at last_message_at,m.context_type,m.context_id,
                EXISTS(SELECT 1 FROM user_role WHERE user_id=c.user_low AND role='OWNER') low_owner,
                EXISTS(SELECT 1 FROM user_role WHERE user_id=c.user_high AND role='OWNER') high_owner,
                EXISTS(SELECT 1 FROM user_role WHERE user_id=c.user_low AND role='CREATOR') low_creator,
                EXISTS(SELECT 1 FROM user_role WHERE user_id=c.user_high AND role='CREATOR') high_creator,
                (%s) unread
            FROM conversation c CROSS JOIN (SELECT ? me) viewer JOIN app_user u ON u.id=IF(c.user_low=?,c.user_high,c.user_low)
            LEFT JOIN user_profile p ON p.user_id=u.id
            LEFT JOIN consultation_message m ON m.id=(SELECT MAX(recent.id) FROM consultation_message recent WHERE recent.conversation_id=c.id)
            """;
    /** 校验当前身份及会话成员资格，读取双方角色、最近一条消息和未读标记。 */
    private Row summaryRow(long id,BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        long me = actor.userId();
        Row row = db.one(CHAT_SUMMARY.formatted(ChatAccess.unread(distributedChat))+" WHERE "+ChatAccess.ID+" AND "+ChatAccess.MEMBER,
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
        var rows=db.list(CHAT_SUMMARY.formatted(ChatAccess.unread(distributedChat))+filter+" ORDER BY m.created_at DESC,m.id DESC,c.id DESC LIMIT ? OFFSET ?",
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
        return new PageResult<>(rows.stream().map(this::message).toList(),page,size,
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
        Long postId=row.nullable("post_id");
        return new Message(row.number("id"),row.number("sender_user_id"),row.text("body"),row.time("created_at"),
                postId==null?"TEXT":"POST_SHARE",postId==null?null:PostShareCards.card(row,json,postId),source(row));
    }
    /** 收藏或取消收藏公开帖子，重复操作不产生重复关系。 */
    public void favorite(long postId,boolean enabled,BusinessActor actor){
        Row post = db.one("SELECT status FROM community_post WHERE id=? FOR UPDATE",postId);
        if (enabled && (post == null || !"PUBLIC".equals(post.text("status")))) throw missing();
        if (post == null) return;
        int changed = enabled
                ? db.update("""
                      INSERT INTO post_favorite(user_id,post_id) SELECT ?,?
                      WHERE NOT EXISTS (SELECT 1 FROM post_favorite WHERE user_id=? AND post_id=?)
                      """,actor.userId(),postId,actor.userId(),postId)
                : db.update("DELETE FROM post_favorite WHERE user_id=? AND post_id=?",actor.userId(),postId);
        if (changed == 1 && postRank != null) postRank.changed(postId);
    }
    /** 由推广模块按本人身份批量读取仍公开且作者未停用的收藏帖子。 */
    @Transactional(readOnly=true)
    public PageResult<com.enjoyrent.promotion.dto.PromotionContracts.Post> favorites(
            BusinessActor actor, int page, int size) {
        return promotion.favorites(actor, page, size);
    }
    /** 本人对公开内容或有权访问的业务提出运营申诉，私有证据仅本人及管理员可读。 */
    public Case report(Report input,BusinessActor actor){
        switch(input.subjectType()) {
            case "POST" -> promotion.detail(input.subjectId());
            case "BOOKING" -> bookings.detail(input.subjectId(),actor);
            case "INTENT" -> leases.detail(input.subjectId(),actor);
            case "REWARD" -> {
                Row reward=db.one("SELECT booking_id FROM reward_claim WHERE id=?",input.subjectId());
                if(reward==null)throw missing();
                bookings.detail(reward.number("booking_id"),actor);
            }
            default -> throw bad("申诉对象不合法");
        }
        if(new HashSet<>(input.evidenceFileIds()).size()!=input.evidenceFileIds().size())throw bad("请勿重复上传同一份凭证");
        for(Long id:input.evidenceFileIds())files.require(id,actor.userId(),FilePurpose.LEASE_EVIDENCE);
        String evidence=json.writeValueAsString(input.evidenceFileIds());
        // 同一举报人并发重试先串行化。仅复用内容完全相同、仍未处理的工单。
        if(db.one("SELECT id FROM app_user WHERE id=? AND enabled=TRUE FOR UPDATE",actor.userId())==null)throw forbidden();
        Row existing=db.one("""
                SELECT * FROM support_case WHERE reporter_user_id=? AND subject_type=? AND subject_id=?
                  AND status='OPEN' AND CAST(reason AS BINARY)=CAST(? AS BINARY) AND evidence_json=CAST(? AS JSON)
                ORDER BY id DESC LIMIT 1 FOR UPDATE
                """,actor.userId(),input.subjectType(),input.subjectId(),input.reason(),evidence);
        if(existing!=null)return caseView(existing);
        long id=db.insert("""
                INSERT INTO support_case(reporter_user_id,subject_type,subject_id,reason,evidence_json)
                VALUES(?,?,?,?,?)
                """,actor.userId(),input.subjectType(),input.subjectId(),input.reason(),evidence);
        promotion.event(actor,"CASE",id,"REPORT",input.reason());
        return myCase(id,actor);
    }
    /** 本人读取申诉，管理员读取核查队列。 */
    @Transactional(readOnly=true)
    public PageResult<Case> cases(BusinessActor actor,int page,int size){
        return actor.roles().contains("ROLE_ADMIN") ? page(" FROM support_case",new Object[]{},page,size,this::caseView)
                : myCases(actor,page,size);
    }
    /** 分页查询本人提交的举报和申诉，管理员在个人页面也只看自己的记录。 */
    @Transactional(readOnly=true)
    public PageResult<Case> myCases(BusinessActor actor,int page,int size) {
        return page(" FROM support_case WHERE reporter_user_id=?",new Object[]{actor.userId()},page,size,this::caseView);
    }
    /** 按工单编号和提交人读取详情，记录不存在或由他人提交时均返回未找到。 */
    @Transactional(readOnly=true)
    public Case myCase(long id,BusinessActor actor) {
        Row row=db.one("SELECT * FROM support_case WHERE id=? AND reporter_user_id=?",id,actor.userId());
        if(row==null)throw missing();
        return caseView(row);
    }
    /** 先按工单筛选并分页，再按主键关联原帖或原预约。缺少关联记录时保留工单并禁止在列表办理。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Case> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter = ReviewQueue.CASES.filter(actor, id, status);
        PageResult.validate(page, size);
        String from = " FROM support_case" + filter.sql();
        var args = new ArrayList<>(Arrays.asList(filter.values()));
        args.add(size);
        args.add((page - 1) * size);
        args.add(actor.userId());
        var rows = db.list("""
                SELECT sc.*, p.author_user_id, b.id AS linked_booking, b.tenant_user_id, b.source_json,
                       COALESCE(b.owner_user_id,c.owner_user_id) AS owner_user_id,
                       (reviewer.user_id IS NOT NULL) AS reviewer_owns
                FROM (SELECT *
                """ + from + """
                 ORDER BY id DESC LIMIT ? OFFSET ?) sc
                LEFT JOIN community_post p ON sc.subject_type='POST' AND p.id=sc.subject_id
                LEFT JOIN cooperation c ON c.id=p.cooperation_id
                LEFT JOIN rental_unit u ON u.id=c.unit_id
                LEFT JOIN rental_property h ON h.id=u.property_id
                LEFT JOIN lease_intent i ON sc.subject_type='INTENT' AND i.id=sc.subject_id
                LEFT JOIN reward_claim r ON sc.subject_type='REWARD' AND r.id=sc.subject_id
                LEFT JOIN booking b ON b.id=CASE sc.subject_type
                    WHEN 'BOOKING' THEN sc.subject_id WHEN 'INTENT' THEN i.booking_id WHEN 'REWARD' THEN r.booking_id END
                LEFT JOIN owner_profile reviewer ON reviewer.user_id=?
                    AND reviewer.verified_owner_id=COALESCE(b.verified_owner_id,h.verified_owner_id)
                ORDER BY sc.id DESC
                """, args.toArray());
        var items = rows.stream().map(row -> caseView(row).withReviewBlocked(reviewBlocked(row, actor.userId()))).toList();
        return new PageResult<>(items, page, size, db.count("SELECT COUNT(*)" + from, filter.values()));
    }

    /** 工单提交人、关联业务参与人及同一产权人的其他账号都需要回避。普通帖子仅核对作者和提交人。 */
    private boolean reviewBlocked(Row row, long reviewer) {
        if (row.number("reporter_user_id") == reviewer) return true;
        if ("POST".equals(row.text("subject_type"))) {
            Long author = row.nullable("author_user_id");
            Long owner = row.nullable("owner_user_id");
            return author == null || author == reviewer || (owner != null && (owner == reviewer || row.number("reviewer_owns") != 0));
        }
        return row.nullable("linked_booking") == null || bookings.reviewBlocked(row, bookings.source(row), reviewer);
    }

    /** 无利益关系管理员保存核查结论，实际业务处理仍须使用相应领域接口。 */
    public void resolve(long id,Resolve input,BusinessActor actor){
        actor.require("ADMIN");
        Row row=db.one("SELECT * FROM support_case WHERE id=? FOR UPDATE",id);
        if(row==null)throw missing();
        if(row.number("reporter_user_id")==actor.userId())throw forbidden();
        if(!row.text("status").equals("OPEN") || row.number("version")!=input.version())throw conflict("申诉状态已变化");
        independent(row,actor);
        db.update("""
                UPDATE support_case SET status='CLOSED',resolution=?,reviewer_user_id=?,
                    resolved_at=UTC_TIMESTAMP(3),version=version+1 WHERE id=?
                """,input.resolution(),actor.userId(),id);
        promotion.event(actor,"CASE",id,"RESOLVE",input.resolution());
        long noticeId=db.insert("""
                INSERT INTO notification(user_id,title,subject_type,subject_id)
                VALUES(?,'举报与申诉已有处理结论','CASE',?)
                """,row.number("reporter_user_id"),id);
        // 旧快照触发器只识别交易和工作台事件。将本人结案通知与工单同事务入箱，不复制私有材料。
        if(distributedChat) CaseNoticeSnapshot.store(db,List.of(noticeId));
    }
    /** 管理员分页读取不可变操作历史。 */
    @Transactional(readOnly=true)
    public PageResult<Event> events(BusinessActor actor,int page,int size){actor.require("ADMIN");return page(" FROM operation_event",new Object[]{},page,size,r->new Event(r.number("id"),r.nullable("actor_user_id"),r.text("actor_kind"),r.text("subject_type"),r.number("subject_id"),r.text("action"),r.text("detail"),r.time("created_at")));}
    /** 本人或管理员查询独立50元预约款历史，保护其他用户的业务明细。 */
    @Transactional(readOnly=true)
    public PageResult<Deposit> deposits(BusinessActor actor,int page,int size){
        return actor.roles().contains("ROLE_ADMIN") ? page(" FROM deposit_transaction",new Object[]{},page,size,this::deposit)
                : myDeposits(actor,page,size);
    }
    /** 仅列出本人作为租客或房东参与的预约款流水，管理员在个人页面也受此限制。 */
    @Transactional(readOnly=true)
    public PageResult<Deposit> myDeposits(BusinessActor actor,int page,int size) {
        return page(" FROM deposit_transaction WHERE booking_id IN "
                + "(SELECT id FROM booking WHERE tenant_user_id=? OR owner_user_id=?)",
                new Object[]{actor.userId(),actor.userId()},page,size,this::deposit);
    }
    /** 将预约款流水转换为展示记录，保留业务类型、以分计的金额、原因和发生时间。 */
    private Deposit deposit(Row row) {
        return new Deposit(row.number("id"),row.number("booking_id"),row.text("kind"),row.number("amount_fen"),
                row.text("reason"),row.time("created_at"));
    }
    /** 只按固定服务端SQL组合有界分页。 */
    private <T> PageResult<T> page(String filter,Object[] params,int page,int size,Function<Row,T> mapper){PageResult.validate(page,size);var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(mapper).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}
    /** 输出私有运营申诉视图。 */
    private Case caseView(Row row) {
        List<Long> ids = new ArrayList<>();
        for (var node : json.readTree(row.text("evidence_json"))) ids.add(node.asLong());
        return new Case(row.number("id"), row.number("reporter_user_id"), row.text("subject_type"),
                row.number("subject_id"), row.text("reason"), ids, row.text("status"), row.number("version"),
                row.text("resolution"), row.time("created_at"), null);
    }
    /** 管理员不得审查自己参与或受益的业务申诉。 */
    private void independent(Row report, BusinessActor actor) {
        String type = report.text("subject_type");
        long id = report.number("subject_id");
        if ("POST".equals(type)) {
            Row post = db.one("""
                    SELECT p.author_user_id, c.owner_user_id, h.verified_owner_id
                    FROM community_post p
                    LEFT JOIN cooperation c ON c.id=p.cooperation_id
                    LEFT JOIN rental_unit u ON u.id=c.unit_id
                    LEFT JOIN rental_property h ON h.id=u.property_id
                    WHERE p.id=?
                    """, id);
            if (post == null) throw missing();
            if (post.number("author_user_id") == actor.userId()
                    || (post.nullable("owner_user_id") != null && promotion.self(post, actor.userId()))) {
                throw forbidden();
            }
            return;
        }
        Row booking = switch (type) {
            case "BOOKING" -> db.one("SELECT * FROM booking WHERE id=?", id);
            case "INTENT" -> db.one("SELECT b.* FROM booking b JOIN lease_intent i ON b.id=i.booking_id WHERE i.id=?", id);
            case "REWARD" -> db.one("SELECT b.* FROM booking b JOIN reward_claim r ON b.id=r.booking_id WHERE r.id=?", id);
            default -> throw conflict("无法核实工单关联业务");
        };
        if (booking == null) throw missing();
        bookings.requireIndependentReviewer(booking, actor);
    }
}
