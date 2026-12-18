package com.enjoyrent.support.share;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.SupportContracts.Message;
import com.enjoyrent.support.SupportContracts.SharedPost;
import com.enjoyrent.support.ChatAccess;
import com.enjoyrent.support.ChatScope;
import com.enjoyrent.support.event.ConversationChanged;
import com.enjoyrent.support.share.PostShareContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 帖子私信分享服务。收件人限定为本人已有实际聊天对象，批次及各消息共用事务与幂等标识，帖子卡片和附言分别保存并在提交后推送。 */
@Service @RequiredArgsConstructor @Transactional(isolation=Isolation.READ_COMMITTED)
public class PostShareService {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean distributedChat;
    private static final String CHATS = """
            FROM conversation c JOIN app_user u ON u.id=IF(c.user_low=?,c.user_high,c.user_low)
            LEFT JOIN user_profile p ON p.user_id=u.id
            JOIN consultation_message m ON m.id=(SELECT MAX(x.id) FROM consultation_message x WHERE x.conversation_id=c.id)
            WHERE u.enabled=TRUE AND
            """+ChatAccess.MEMBER+" AND (?='' OR LOCATE(?,u.username)>0 OR LOCATE(?,COALESCE(p.display_name,''))>0)";
    /** 从当前用户的个人会话中分页查找可以接收帖子分享的联系人。 */
    @Transactional(readOnly=true)
    public PageResult<Recipient> recipients(BusinessActor actor,String q,int page,int size) {
        return recipients(actor,q,page,size,ChatScope.PERSONAL);
    }
    /** 校验工作台身份，在已有消息且对方账号已启用的会话中按用户名或昵称搜索，最近联系的排在前面。 */
    @Transactional(readOnly=true)
    public PageResult<Recipient> recipients(BusinessActor actor,String q,int page,int size,ChatScope scope) {
        scope.authorize(actor);
        PageResult.validate(page,size);
        if(q.length()>100)throw bad("搜索词过长");
        String query=q.strip();
        long me=actor.userId();
        Object[] args={me,me,scope.name(),me,scope.name(),query,query,query};
        var paged=new ArrayList<>(Arrays.asList(args));
        paged.add(size);
        paged.add((page-1)*size);
        var rows=db.list("SELECT c.*,u.id peer_id,u.username,COALESCE(p.display_name,u.username) display_name,m.created_at "
                +CHATS+" ORDER BY m.created_at DESC,m.id DESC,c.id DESC LIMIT ? OFFSET ?",paged.toArray());
        return new PageResult<>(rows.stream().map(r->new Recipient(r.number("peer_id"),r.text("username"),r.text("display_name"),
                r.number("id"),r.time("created_at"),ChatAccess.scopeOf(r,r.number("peer_id")))).toList(),
                page,size,db.count("SELECT COUNT(*) "+CHATS,args));
    }
    /** 以个人聊天身份将帖子和可选附言发送给选中的已有会话。 */
    public Result share(long postId,Share input,BusinessActor actor) {return share(postId,input,actor,ChatScope.PERSONAL);}
    /** 验证当前身份对各目标会话的访问权，在同一事务中保存分享批次、帖子卡片和附言。重试相同请求时返回已有结果。 */
    public Result share(long postId,Share input,BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        if(input.conversationIds()==null || input.conversationIds().isEmpty() || input.conversationIds().size()>50
                || input.requestId()==null || input.note()==null || input.note().length()>1000)throw bad("分享参数不合法");
        if(input.conversationIds().stream().anyMatch(id->id==null || id<=0))throw bad("目标会话不合法");
        var targets=new TreeSet<Long>();
        for(long id:input.conversationIds()) targets.add(ChatAccess.member(db,id,actor,scope,false).number("id"));
        String note=input.note().trim();
        Row prior=db.one("SELECT * FROM post_share_request WHERE sender_user_id=? AND request_id=?",actor.userId(),input.requestId().toString());
        if(prior!=null) {
            validate(prior,postId,note,targets);
            return result(prior.number("id"),input.requestId());
        }
        Row post=db.one("SELECT id,author_user_id FROM community_post WHERE id=? AND status='PUBLIC' FOR UPDATE",postId);
        if(post==null || db.count("SELECT COUNT(*) FROM app_user WHERE id=? AND enabled=TRUE",post.number("author_user_id"))!=1)throw missing();
        db.update("INSERT INTO post_share_request(sender_user_id,post_id,request_id,note,recipients_json) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE request_id=request_id",
                actor.userId(),postId,input.requestId().toString(),note,json.writeValueAsString(targets));
        Row batch=db.one("SELECT * FROM post_share_request WHERE sender_user_id=? AND request_id=? FOR UPDATE",actor.userId(),input.requestId().toString());
        validate(batch,postId,note,targets);
        long batchId=batch.number("id");
        if(db.count("SELECT COUNT(*) FROM post_share_recipient WHERE request_id=?",batchId)>0)return result(batchId,input.requestId());
        SharedPost snapshot=PostShareCards.read(db,json,postId);
        if(!snapshot.available()) throw missing();
        for(long id:targets) {
            Row c=ChatAccess.member(db,id,actor,scope,true);
            long peer=ChatAccess.other(c,actor.userId());
            if(db.one("SELECT id FROM app_user WHERE id=? AND enabled=TRUE",peer)==null
                    || db.one("SELECT id FROM consultation_message WHERE conversation_id=? LIMIT 1",id)==null)throw missing();
            long card=save(c,peer,snapshot,null,key(input.requestId(),id,"POST"),actor);
            Long text=note.isEmpty()?null:save(c,peer,null,note,key(input.requestId(),id,"NOTE"),actor);
            db.update("INSERT INTO post_share_recipient(request_id,recipient_user_id,conversation_id,post_message_id,note_message_id) VALUES(?,?,?,?,?)",
                    batchId,peer,id,card,text);
        }
        return result(batchId,input.requestId());
    }
    /** 比对原请求的帖子、附言和去重后的目标会话集合，拒绝将同一请求号用于其他分享。 */
    private void validate(Row row,long postId,String note,Set<Long> targets) {
        Set<Long> original=new HashSet<>();
        json.readTree(row.text("recipients_json")).forEach(id->original.add(id.asLong()));
        if(row.number("post_id")!=postId || !row.text("note").equals(note) || !original.equals(targets))
            throw conflict("分享标识已被用于其他内容，请刷新后重试");
    }
    /** 从已提交批次返回消息标识，不重复发送或建立新会话。 */
    private Result result(long id,UUID request){return new Result(request,db.list("SELECT * FROM post_share_recipient WHERE request_id=? ORDER BY conversation_id",id).stream().map(r->new Delivery(r.number("recipient_user_id"),r.number("conversation_id"),r.number("post_message_id"),r.nullable("note_message_id"))).toList());}
    /** 根据批次和目标会话派生稳定且分离的消息UUID，附言与帖子永远不是同一消息。 */
    private UUID key(UUID request,long conversation,String kind){return UUID.nameUUIDFromBytes((request+"|conversation|"+conversation+"|"+kind).getBytes(StandardCharsets.UTF_8));}
    /** 持久化一条消息、可选帖子引用和通知，并发布由现有WebSocket提交后监听器处理的事件。 */
    private long save(Row c,long recipient,SharedPost card,String note,UUID request,BusinessActor actor){
        long conversation=c.number("id");
        String body=note==null?"分享了一个帖子":note;
        long id=db.insert("INSERT INTO consultation_message(conversation_id,sender_user_id,body,request_id) VALUES(?,?,?,?)",
                conversation,actor.userId(),body,request.toString());
        if(card!=null)db.update("INSERT INTO message_post_share(message_id,post_id) VALUES(?,?)",id,card.postId());
        if (!distributedChat)
            db.insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'收到新的私信消息','CONVERSATION',?)",recipient,conversation);
        Row row=db.one("SELECT created_at FROM consultation_message WHERE id=?",id);
        Message message=new Message(id,actor.userId(),body,row.time("created_at"),card==null?"TEXT":"POST_SHARE",card);
        events.publishEvent(new ConversationChanged(conversation,actor.userId(),ChatAccess.scopeOf(c,actor.userId()),
                recipient,ChatAccess.scopeOf(c,recipient),request,message,"NEW_MESSAGE"));
        return id;
    }
}
