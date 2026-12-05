package com.enjoyrent.support;

import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.common.api.PageResult;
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
    @Autowired(required=false)
    private PostRankEvents postRank;
    /** 本人读取展示资料，尚未设置时以登录名作为默认展示名。 */
    @Transactional(readOnly=true)
    public Profile profile(BusinessActor actor){Row row=db.one("SELECT COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id WHERE u.id=?",actor.userId());if(row==null)throw missing();return new Profile(row.text("display_name"),row.text("bio"));}
    /** 保存本人的展示名和简介，不能通过资料接口修改角色或实名核实记录。 */
    public void updateProfile(Profile input,BusinessActor actor){db.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,?,?) ON DUPLICATE KEY UPDATE display_name=VALUES(display_name),bio=VALUES(bio)",actor.userId(),input.displayName().trim(),input.bio().trim());}
    // 聊天通知仅用于本身份的消息中心，通用通知列表也不得泄露或标读另一身份的会话。
    private static final String NOTICE_SCOPE = " FROM notification n WHERE n.user_id=? AND (n.subject_type<>'CONVERSATION' OR EXISTS "+
            "(SELECT 1 FROM conversation c WHERE c.id=n.subject_id AND "+ChatAccess.MEMBER+"))";
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size) {return notices(actor,page,size,ChatScope.PERSONAL);}
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size,ChatScope scope) {
        scope.authorize(actor);
        long me=actor.userId();
        return page(NOTICE_SCOPE,new Object[]{me,me,scope.name(),me,scope.name()},page,size,
                r->new Notice(r.number("id"),r.text("title"),r.text("subject_type"),r.number("subject_id"),r.time("read_at"),r.time("created_at")));
    }
    public void read(long id,BusinessActor actor) { read(id,actor,ChatScope.PERSONAL); }
    public void read(long id,BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        long me=actor.userId();
        Row row=db.one("SELECT n.*"+NOTICE_SCOPE+" AND n.id=? FOR UPDATE",me,me,scope.name(),me,scope.name(),id);
        if(row==null) throw missing();
        if(db.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE id=? AND read_at IS NULL",id)>0
                && "CONVERSATION".equals(row.text("subject_type")))
            events.publishEvent(ConversationChanged.read(row.number("subject_id"),me,scope));
    }
    public Conversation contact(Contact input, BusinessActor actor) { return contact(input, actor, ChatScope.PERSONAL); }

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
                EXISTS(SELECT 1 FROM notification WHERE user_id=? AND subject_type='CONVERSATION'
                       AND subject_id=c.id AND read_at IS NULL) unread
            FROM conversation c JOIN app_user u ON u.id=IF(c.user_low=?,c.user_high,c.user_low)
            LEFT JOIN user_profile p ON p.user_id=u.id
            LEFT JOIN consultation_message m ON m.id=(SELECT MAX(recent.id) FROM consultation_message recent WHERE recent.conversation_id=c.id)
            """;
    private Row summaryRow(long id,BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        long me = actor.userId();
        Row row = db.one(CHAT_SUMMARY+" WHERE "+ChatAccess.ID+" AND "+ChatAccess.MEMBER,
                me,me,id,id,me,scope.name(),me,scope.name());
        if (row == null) throw missing();
        return row;
    }
    private Participant party(Row c,String end) {
        return new Participant(c.number("user_"+end),ChatScope.valueOf(c.text(end+"_scope")),
                c.number(end+"_creator") != 0,c.number(end+"_owner") != 0);
    }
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
    private Context source(Row row) {
        return row.text("context_type")==null ? null : new Context(row.text("context_type"),row.number("context_id"));
    }
    @Transactional(readOnly=true)
    public Conversation conversationDetail(long id,BusinessActor actor) {return conversationDetail(id,actor,ChatScope.PERSONAL);}
    @Transactional(readOnly=true)
    public Conversation conversationDetail(long id,BusinessActor actor,ChatScope scope) {
        return summary(summaryRow(id,actor,scope),actor,true,null);
    }
    @Transactional(readOnly=true)
    public PageResult<Conversation> conversations(BusinessActor actor,int page,int size) {return conversations(actor,page,size,ChatScope.PERSONAL);}
    @Transactional(readOnly=true)
    public PageResult<Conversation> conversations(BusinessActor actor,int page,int size,ChatScope scope) {
        PageResult.validate(page,size);
        scope.authorize(actor);
        long me=actor.userId();
        String filter=" WHERE "+ChatAccess.MEMBER;
        var rows=db.list(CHAT_SUMMARY+filter+" ORDER BY m.created_at DESC,m.id DESC,c.id DESC LIMIT ? OFFSET ?",
                me,me,me,scope.name(),me,scope.name(),size,(page-1)*size);
        return new PageResult<>(rows.stream().map(r->summary(r,actor,false,null)).toList(),page,size,
                db.count("SELECT COUNT(*) FROM conversation c"+filter,me,scope.name(),me,scope.name()));
    }

    @Transactional(readOnly=true)
    public PageResult<Message> messages(long id,BusinessActor actor,int page,int size) {return messages(id,actor,page,size,ChatScope.PERSONAL);}
    @Transactional(readOnly=true)
    public PageResult<Message> messages(long id,BusinessActor actor,int page,int size,ChatScope scope) {
        long target=ChatAccess.member(db,id,actor,scope,false).number("id");
        return page(" FROM consultation_message WHERE conversation_id=?",new Object[]{target},page,size,this::message);
    }
    public Message send(long id,Send input,BusinessActor actor) {return send(id,input,actor,ChatScope.PERSONAL);}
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
        db.insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'收到新的咨询留言','CONVERSATION',?)",other,target);
        Message saved=message(db.one("SELECT * FROM consultation_message WHERE id=?",mid));
        events.publishEvent(new ConversationChanged(target,actor.userId(),scope,other,ChatAccess.scopeOf(c,other),input.requestId(),saved,"NEW_MESSAGE"));
        return saved;
    }
    private Message message(Row row) {
        Row share=db.one("SELECT post_id FROM message_post_share WHERE message_id=?",row.number("id"));
        return new Message(row.number("id"),row.number("sender_user_id"),row.text("body"),row.time("created_at"),
                share==null?"TEXT":"POST_SHARE",share==null?null:com.enjoyrent.support.share.PostShareCards.read(db,json,share.number("post_id")),source(row));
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
    /** 读取本人收藏中当前仍公开的帖子，隐藏内容不会被收藏入口重新公开。 */
    @Transactional(readOnly=true)
    public PageResult<com.enjoyrent.promotion.dto.PromotionContracts.Post> favorites(BusinessActor actor,int page,int size){PageResult.validate(page,size);String filter=" FROM community_post WHERE status='PUBLIC' AND id IN (SELECT post_id FROM post_favorite WHERE user_id=?)";return new PageResult<>(db.list("SELECT id"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",actor.userId(),size,(page-1)*size).stream().map(r->promotion.detail(r.number("id"))).toList(),page,size,db.count("SELECT COUNT(*)"+filter,actor.userId()));}
    /** 本人对公开内容或有权访问的业务提出运营申诉，私有证据仅本人及管理员可读。 */
    public Case report(Report input,BusinessActor actor){
        switch(input.subjectType()){case "POST"->promotion.detail(input.subjectId());case "BOOKING"->bookings.detail(input.subjectId(),actor);case "INTENT"->leases.detail(input.subjectId(),actor);case "REWARD"->{Row reward=db.one("SELECT booking_id FROM reward_claim WHERE id=?",input.subjectId());if(reward==null)throw missing();bookings.detail(reward.number("booking_id"),actor);}default->throw bad("申诉对象不合法");}
        for(Long id:input.evidenceFileIds())files.require(id,actor.userId(),FilePurpose.LEASE_EVIDENCE);
        long id=db.insert("INSERT INTO support_case(reporter_user_id,subject_type,subject_id,reason,evidence_json) VALUES(?,?,?,?,?)",actor.userId(),input.subjectType(),input.subjectId(),input.reason().trim(),json.writeValueAsString(input.evidenceFileIds()));promotion.event(actor,"CASE",id,"REPORT",input.reason());return caseView(db.one("SELECT * FROM support_case WHERE id=?",id));
    }
    /** 本人读取申诉，管理员读取核查队列。 */
    @Transactional(readOnly=true)
    public PageResult<Case> cases(BusinessActor actor,int page,int size){return actor.roles().contains("ROLE_ADMIN")?page(" FROM support_case",new Object[]{},page,size,this::caseView):page(" FROM support_case WHERE reporter_user_id=?",new Object[]{actor.userId()},page,size,this::caseView);}
    /** 无利益关系管理员保存核查结论，实际业务处理仍须使用相应领域接口。 */
    public void resolve(long id,Resolve input,BusinessActor actor){actor.require("ADMIN");Row row=db.one("SELECT * FROM support_case WHERE id=? FOR UPDATE",id);if(row==null)throw missing();if(row.number("reporter_user_id")==actor.userId())throw forbidden();if(!row.text("status").equals("OPEN") || row.number("version")!=input.version())throw conflict("申诉状态已变化");independent(row,actor);db.update("UPDATE support_case SET status='CLOSED',resolution=?,reviewer_user_id=?,resolved_at=UTC_TIMESTAMP(3),version=version+1 WHERE id=?",input.resolution(),actor.userId(),id);promotion.event(actor,"CASE",id,"RESOLVE",input.resolution());db.insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'运营申诉已有处理结论','CASE',?)",row.number("reporter_user_id"),id);}
    /** 管理员分页读取不可变操作历史。 */
    @Transactional(readOnly=true)
    public PageResult<Event> events(BusinessActor actor,int page,int size){actor.require("ADMIN");return page(" FROM operation_event",new Object[]{},page,size,r->new Event(r.number("id"),r.nullable("actor_user_id"),r.text("actor_kind"),r.text("subject_type"),r.number("subject_id"),r.text("action"),r.text("detail"),r.time("created_at")));}
    /** 本人或管理员查询独立50元预约款历史，保护其他用户的业务明细。 */
    @Transactional(readOnly=true)
    public PageResult<Deposit> deposits(BusinessActor actor,int page,int size){String filter=actor.roles().contains("ROLE_ADMIN")?" FROM deposit_transaction":" FROM deposit_transaction WHERE booking_id IN (SELECT id FROM booking WHERE tenant_user_id=? OR owner_user_id=?)";Object[] args=actor.roles().contains("ROLE_ADMIN")?new Object[]{}:new Object[]{actor.userId(),actor.userId()};return page(filter,args,page,size,r->new Deposit(r.number("id"),r.number("booking_id"),r.text("kind"),r.number("amount_fen"),r.text("reason"),r.time("created_at")));}
    /** 只按固定服务端SQL组合有界分页。 */
    private <T> PageResult<T> page(String filter,Object[] params,int page,int size,Function<Row,T> mapper){PageResult.validate(page,size);var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(mapper).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}
    /** 输出私有运营申诉视图。 */
    private Case caseView(Row row){List<Long> ids=new ArrayList<>();for(var node:json.readTree(row.text("evidence_json")))ids.add(node.asLong());return new Case(row.number("id"),row.number("reporter_user_id"),row.text("subject_type"),row.number("subject_id"),row.text("reason"),ids,row.text("status"),row.number("version"),row.text("resolution"),row.time("created_at"));}
    /** 管理员不得审查自己参与或受益的业务申诉。 */
    private void independent(Row report,BusinessActor actor){String type=report.text("subject_type");long id=report.number("subject_id");if(type.equals("POST")){Row post=db.one("SELECT author_user_id FROM community_post WHERE id=?",id);if(post!=null && post.number("author_user_id")==actor.userId())throw forbidden();if(db.count("SELECT COUNT(*) FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id WHERE p.id=? AND c.owner_user_id=?",id,actor.userId())>0)throw forbidden();return;}Row booking;if(type.equals("BOOKING"))booking=db.one("SELECT * FROM booking WHERE id=?",id);else {Row parent=type.equals("INTENT")?db.one("SELECT booking_id FROM lease_intent WHERE id=?",id):db.one("SELECT booking_id FROM reward_claim WHERE id=?",id);booking=parent==null?null:db.one("SELECT * FROM booking WHERE id=?",parent.number("booking_id"));}if(booking!=null && (booking.number("owner_user_id")==actor.userId() || booking.number("tenant_user_id")==actor.userId() || (bookings.source(booking)!=null && bookings.source(booking).creatorUserId()==actor.userId())))throw forbidden();}
}
