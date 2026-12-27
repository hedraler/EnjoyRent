package com.enjoyrent.support;

import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.*;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import java.util.*;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

@Service @RequiredArgsConstructor
public class SupportService {
    private final TradeDirectory directory;
    private final TradeReservations tx;
    private final TradeFacts facts;
    private final BookingService bookings;
    private final LeaseService leases;
    private final BusinessStore db;
    private final ObjectMapper json;

    public Case report(Report input,BusinessActor actor){
        if(input.unitId()!=null && !input.subjectType().equals("PROPERTY"))throw bad("仅房源投诉能指定出租单元");
        if(new HashSet<>(input.evidenceFileIds()).size()!=input.evidenceFileIds().size())throw bad("请勿重复上传同一份凭证");
        String data=json.writeValueAsString(input.evidenceFileIds());
        Case prior=retry(input,actor,data);
        if(prior!=null)return prior;
        directory.files(actor.userId(),input.evidenceFileIds());
        switch(input.subjectType()){
            case "POST" -> {
                var posts=directory.call("promotion","/internal/posts/cards",
                        new Display.Keys(List.of(input.subjectId())),Display.Post[].class);
                if(posts.length!=1 || posts[0].id()!=input.subjectId())throw missing();
            }
            case "PROPERTY" -> {
                var home=directory.home(input.subjectId());
                if(input.unitId()!=null && !json.readTree(home.snapshot()).path("units").valueStream()
                        .anyMatch(item->item.path("id").asLong()==input.unitId()))throw missing();
            }
            case "BOOKING" -> bookings.detail(input.subjectId(),actor);
            case "INTENT" -> leases.detail(input.subjectId(),actor);
            case "REWARD" -> {
                var linked=db.one("SELECT booking_id FROM reward_claim WHERE id=?",input.subjectId());
                if(linked==null)throw missing();
                bookings.detail(linked.number("booking_id"),actor);
            }
            default -> throw bad("申诉对象不合法");
        }
        return tx.transaction(()->{
            facts.lock("CASE",actor.userId());
            var duplicate=retry(input,actor,data);
            if(duplicate!=null)return duplicate;
            Row same=db.one((db.postgres() ? """
                SELECT * FROM support_case WHERE reporter_user_id=? AND subject_type=? AND subject_id=?
                  AND unit_id IS NOT DISTINCT FROM ? AND status='OPEN' AND reason=?
                  AND evidence_json=CAST(? AS jsonb) ORDER BY id DESC LIMIT 1 FOR UPDATE
                """ : """
                SELECT * FROM support_case WHERE reporter_user_id=? AND subject_type=? AND subject_id=?
                  AND unit_id <=> ? AND status='OPEN' AND CAST(reason AS BINARY)=CAST(? AS BINARY)
                  AND evidence_json=CAST(? AS JSON) ORDER BY id DESC LIMIT 1 FOR UPDATE
                """),actor.userId(),input.subjectType(),input.subjectId(),input.unitId(),input.reason(),data);
            if(same!=null)return caseView(same);
            long id=db.insert("""
                INSERT INTO support_case(reporter_user_id,subject_type,subject_id,unit_id,reason,evidence_json,request_id)
                VALUES(?,?,?,?,?,?,?)
                """,actor.userId(),input.subjectType(),input.subjectId(),input.unitId(),input.reason(),data,
                    Objects.toString(input.requestId(),null));
            facts.event(actor,"CASE",id,"REPORT","提交"+input.subjectType()+"工单");
            return myCase(id,actor);
        });
    }
    private Case retry(Report q,BusinessActor actor,String evidence){
        if(q.requestId()==null)return null;
        var r=db.one("SELECT * FROM support_case WHERE reporter_user_id=? AND request_id=?",actor.userId(),q.requestId().toString());
        if(r==null)return null;
        var prior=caseView(r);
        if(!prior.subjectType().equals(q.subjectType()) || prior.subjectId()!=q.subjectId()
                || !Objects.equals(prior.unitId(),q.unitId()) || !prior.reason().equals(q.reason())
                || !prior.evidenceFileIds().equals(q.evidenceFileIds()))throw conflict("请求号已用于其他投诉");
        return prior;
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
    public PageResult<Case> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter=ReviewQueue.CASES.filter(actor,id,status);
        PageResult.validate(page,size);
        var args=new ArrayList<>(Arrays.asList(filter.values()));
        args.add(size);
        args.add((page-1)*size);
        var rows=db.list("SELECT * FROM support_case"+filter.sql()+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray());
        var blocked=blocked(rows,actor);
        var cases=rows.stream().map(r->caseView(r).withReviewBlocked(blocked.contains(r.number("id")))).toList();
        return new PageResult<>(cases,page,size,db.count("SELECT COUNT(*) FROM support_case"+filter.sql(),filter.values()));
    }

    /** 每页一次核对产权关系，一次读帖子作者、合作归属，一次读房源。交易参与人只读本地。 */
    private Set<Long> blocked(List<Row> rows,BusinessActor actor){
        long user=actor.userId();
        Set<Long> result=new HashSet<>();
        if(rows.isEmpty())return result;
        Long ref=directory.call("user","/internal/users/owner",user,PublicIdentity.Owner.class).verifiedId();
        var parties=new HashMap<String,Display.Interests>();
        var posts=ids(rows,"POST");
        if(!posts.ids().isEmpty()){
            for(var p:directory.call("promotion","/internal/moderation/posts",posts,Display.Interests[].class))
                parties.put("POST"+p.id(),p);
        }
        var homes=ids(rows,"PROPERTY");
        if(!homes.ids().isEmpty()){
            for(var h:directory.inventory("homes",homes,Inventory.Listing[].class))
                parties.put("PROPERTY"+h.id(),new Display.Interests(h.id(),h.owner(),h.owner(),h.ownerRef()));
        }
        var localIds=rows.stream().filter(r->!Set.of("POST","PROPERTY").contains(r.text("subject_type")))
                .map(r->r.number("id")).toList();
        if(!localIds.isEmpty()){
            for(var b:db.list("""
                SELECT s.id complaint,b.* FROM support_case s
                LEFT JOIN lease_intent i ON s.subject_type='INTENT' AND i.id=s.subject_id
                LEFT JOIN reward_claim r ON s.subject_type='REWARD' AND r.id=s.subject_id
                JOIN booking b ON b.id=CASE s.subject_type WHEN 'BOOKING' THEN s.subject_id
                    WHEN 'INTENT' THEN i.booking_id WHEN 'REWARD' THEN r.booking_id END
                WHERE s.id IN (
                """+String.join(",",Collections.nCopies(localIds.size(),"?"))+")",localIds.toArray())){
                var source=bookings.source(b);
                if(source!=null && source.creatorUserId()==user)result.add(b.number("complaint"));
                parties.put("CASE"+b.number("complaint"),new Display.Interests(b.number("id"),b.number("tenant_user_id"),
                        b.number("owner_user_id"),b.number("verified_owner_id")));
            }
        }
        for(var row:rows){
            String type=row.text("subject_type");
            var p=parties.get(Set.of("POST","PROPERTY").contains(type)?type+row.number("subject_id"):"CASE"+row.number("id"));
            if(row.number("reporter_user_id")==user || p==null || p.author()==user ||
                    (p.owner()!=null && (p.owner()==user || p.ownerRef()==null || p.ownerRef().equals(ref))))
                result.add(row.number("id"));
        }
        return result;
    }
    private Display.Keys ids(List<Row> rows,String type){
        return new Display.Keys(rows.stream().filter(r->r.text("subject_type").equals(type))
                    .map(r->r.number("subject_id")).distinct().toList());
    }

    public void resolve(long id,Resolve input,BusinessActor actor){
        actor.require("ADMIN");
        Row row=db.one("SELECT * FROM support_case WHERE id=?",id);
        if(row==null)throw missing();
        if(blocked(List.of(row),actor).contains(id))throw forbidden();
        tx.transaction(()->{
            if(db.update("""
                UPDATE support_case SET status='CLOSED',resolution=?,reviewer_user_id=?,
                    resolved_at=CURRENT_TIMESTAMP(3),version=version+1
                WHERE id=? AND version=? AND status='OPEN'
                """,input.resolution(),actor.userId(),id,input.version())!=1)throw conflict("申诉状态已变化");
            facts.event(actor,"CASE",id,"RESOLVE","申诉已核查");
            return true;
        });
    }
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
                row.text("resolution"), row.time("created_at"), row.nullable("unit_id"), null);
    }
}
