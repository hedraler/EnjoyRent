package com.enjoyrent.support;

import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.promotion.PromotionService;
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
    /** 本人读取展示资料，尚未设置时以登录名作为默认展示名。 */
    @Transactional(readOnly=true)
    public Profile profile(BusinessActor actor){Row row=db.one("SELECT COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id WHERE u.id=?",actor.userId());if(row==null)throw missing();return new Profile(row.text("display_name"),row.text("bio"));}
    /** 保存本人的展示名和简介，不能通过资料接口修改角色或实名核实记录。 */
    public void updateProfile(Profile input,BusinessActor actor){db.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,?,?) ON DUPLICATE KEY UPDATE display_name=VALUES(display_name),bio=VALUES(bio)",actor.userId(),input.displayName().trim(),input.bio().trim());}
    /** 本人分页读取站内通知。 */
    @Transactional(readOnly=true)
    public PageResult<Notice> notices(BusinessActor actor,int page,int size){return page(" FROM notification WHERE user_id=?",new Object[]{actor.userId()},page,size,r->new Notice(r.number("id"),r.text("title"),r.text("subject_type"),r.number("subject_id"),r.time("read_at"),r.time("created_at")));}
    /** 幂等标记本人通知已读，不允许修改其他用户通知。 */
    public void read(long id,BusinessActor actor){if(db.update("UPDATE notification SET read_at=COALESCE(read_at,UTC_TIMESTAMP(3)) WHERE id=? AND user_id=?",id,actor.userId())!=1)throw missing();}
    /** 根据公开房源房东或帖子作者建立咨询，禁止客户端任意指定接收人。 */
    public Conversation contact(Contact input,BusinessActor actor){
        long other;if(input.contextType().equals("POST"))other=promotion.detail(input.contextId()).authorUserId();else {Row row=db.one("SELECT owner_user_id FROM rental_property WHERE id=? AND status='APPROVED' AND published=TRUE",input.contextId());if(row==null)throw missing();other=row.number("owner_user_id");}
        if(other==actor.userId())throw bad("不能向本人发起咨询");long low=Math.min(other,actor.userId()),high=Math.max(other,actor.userId());
        db.update("INSERT INTO conversation(user_low,user_high,context_type,context_id) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE id=id",low,high,input.contextType(),input.contextId());
        Row row=db.one("SELECT * FROM conversation WHERE user_low=? AND user_high=? AND context_type=? AND context_id=?",low,high,input.contextType(),input.contextId());
        events.publishEvent(new ConversationChanged(row.number("id"), low, high, null, null));
        return conversation(row,actor);
    }
    /** 本人分页读取参与会话及对方公开昵称、最近留言，按最近互动排序，不公开私有账号资料。 */
    @Transactional(readOnly=true)
    public PageResult<Conversation> conversations(BusinessActor actor,int page,int size){
        PageResult.validate(page,size);
        String filter=" WHERE c.user_low=? OR c.user_high=?";
        String sql="SELECT c.*,COALESCE(p.display_name,u.username) other_display_name,m.body last_message,m.created_at last_message_at"
                +" FROM conversation c JOIN app_user u ON u.id=CASE WHEN c.user_low=? THEN c.user_high ELSE c.user_low END"
                +" LEFT JOIN user_profile p ON p.user_id=u.id"
                +" LEFT JOIN consultation_message m ON m.id=(SELECT MAX(recent.id) FROM consultation_message recent WHERE recent.conversation_id=c.id)";
        return new PageResult<>(db.list(sql+filter+" ORDER BY COALESCE(m.created_at,'1970-01-01') DESC,c.id DESC LIMIT ? OFFSET ?",
                actor.userId(),actor.userId(),actor.userId(),size,(page-1)*size).stream().map(r->conversation(r,actor)).toList(),
                page,size,db.count("SELECT COUNT(*) FROM conversation c"+filter,actor.userId(),actor.userId()));
    }
    /** 按会话分页读取消息，只允许两位参与人访问。 */
    @Transactional(readOnly=true)
    public PageResult<Message> messages(long id,BusinessActor actor,int page,int size){conversationRow(id,actor);return page(" FROM consultation_message WHERE conversation_id=?",new Object[]{id},page,size,r->new Message(r.number("id"),r.number("sender_user_id"),r.text("body"),r.time("created_at")));}
    /** 在会话锁下幂等保存文字消息与通知，发布提交后推送事件并返回首次保存的结果。 */
    public Message send(long id, Send input, BusinessActor actor) {
        Row conversation = conversationRow(id, actor);
        db.one("SELECT id FROM conversation WHERE id=? FOR UPDATE", id);
        Row prior = db.one("SELECT * FROM consultation_message WHERE sender_user_id=? AND request_id=?",
                actor.userId(), input.requestId().toString());
        if (prior != null) {
            if (prior.number("conversation_id") != id || !prior.text("body").equals(input.body().trim())) {
                throw conflict("同一消息标识不能复用不同内容");
            }
            return message(prior);
        }
        long messageId = db.insert(
                "INSERT INTO consultation_message(conversation_id,sender_user_id,body,request_id) VALUES(?,?,?,?)",
                id, actor.userId(), input.body().trim(), input.requestId().toString());
        long other = conversation.number("user_low") == actor.userId()
                ? conversation.number("user_high") : conversation.number("user_low");
        db.insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'收到新的咨询留言','CONVERSATION',?)",
                other, id);
        Message saved = message(db.one("SELECT * FROM consultation_message WHERE id=?", messageId));
        events.publishEvent(new ConversationChanged(id, actor.userId(), other, input.requestId(), saved));
        return saved;
    }

    /** 将已持久化的消息转换为可供参与双方读取或推送的结果。 */
    private Message message(Row row) {
        return new Message(row.number("id"), row.number("sender_user_id"), row.text("body"), row.time("created_at"));
    }
    /** 收藏或取消收藏公开帖子，重复操作不产生重复关系。 */
    public void favorite(long postId,boolean enabled,BusinessActor actor){if(enabled){promotion.detail(postId);db.update("INSERT INTO post_favorite(user_id,post_id) VALUES(?,?) ON DUPLICATE KEY UPDATE user_id=user_id",actor.userId(),postId);}else db.update("DELETE FROM post_favorite WHERE user_id=? AND post_id=?",actor.userId(),postId);}
    /** 读取本人收藏中当前仍公开的帖子，隐藏内容不会被收藏入口重新公开。 */
    @Transactional(readOnly=true)
    public PageResult<com.enjoyrent.promotion.PromotionContracts.Post> favorites(BusinessActor actor,int page,int size){PageResult.validate(page,size);String filter=" FROM community_post WHERE status='PUBLIC' AND id IN (SELECT post_id FROM post_favorite WHERE user_id=?)";return new PageResult<>(db.list("SELECT id"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",actor.userId(),size,(page-1)*size).stream().map(r->promotion.detail(r.number("id"))).toList(),page,size,db.count("SELECT COUNT(*)"+filter,actor.userId()));}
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
    /** 核实当前用户为会话双方之一。 */
    private Row conversationRow(long id,BusinessActor actor){Row row=db.one("SELECT * FROM conversation WHERE id=? AND (user_low=? OR user_high=?)",id,actor.userId(),actor.userId());if(row==null)throw missing();return row;}
    /** 输出会话上下文、对方标识及可选公开昵称与最近留言摘要。 */
    private Conversation conversation(Row row,BusinessActor actor){return new Conversation(row.number("id"),row.number("user_low")==actor.userId()?row.number("user_high"):row.number("user_low"),row.text("context_type"),row.number("context_id"),row.text("other_display_name"),row.text("last_message"),row.time("last_message_at"));}
    /** 输出私有运营申诉视图。 */
    private Case caseView(Row row){List<Long> ids=new ArrayList<>();for(var node:json.readTree(row.text("evidence_json")))ids.add(node.asLong());return new Case(row.number("id"),row.number("reporter_user_id"),row.text("subject_type"),row.number("subject_id"),row.text("reason"),ids,row.text("status"),row.number("version"),row.text("resolution"),row.time("created_at"));}
    /** 管理员不得审查自己参与或受益的业务申诉。 */
    private void independent(Row report,BusinessActor actor){String type=report.text("subject_type");long id=report.number("subject_id");if(type.equals("POST")){Row post=db.one("SELECT author_user_id FROM community_post WHERE id=?",id);if(post!=null && post.number("author_user_id")==actor.userId())throw forbidden();if(db.count("SELECT COUNT(*) FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id WHERE p.id=? AND c.owner_user_id=?",id,actor.userId())>0)throw forbidden();return;}Row booking;if(type.equals("BOOKING"))booking=db.one("SELECT * FROM booking WHERE id=?",id);else {Row parent=type.equals("INTENT")?db.one("SELECT booking_id FROM lease_intent WHERE id=?",id):db.one("SELECT booking_id FROM reward_claim WHERE id=?",id);booking=parent==null?null:db.one("SELECT * FROM booking WHERE id=?",parent.number("booking_id"));}if(booking!=null && (booking.number("owner_user_id")==actor.userId() || booking.number("tenant_user_id")==actor.userId() || (bookings.source(booking)!=null && bookings.source(booking).creatorUserId()==actor.userId())))throw forbidden();}
}
