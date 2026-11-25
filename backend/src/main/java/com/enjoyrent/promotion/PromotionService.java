package com.enjoyrent.promotion;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.PromotionContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 推广与内容业务服务，负责创作者入驻、合作报价决定、带房源卡的帖子及登录来源记录。合作变更与来源写入统一先锁房源，接受预约时可以在相同锁下固定有效来源；历史快照不被后续点击或撤销覆盖。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class PromotionService {
    public static final String RULES="2026-11-independent";
    private final BusinessStore db;
    private final FileReferenceValidator files;
    private final ObjectMapper json;

    /** 本人确认推广规则后幂等取得创作者角色，不授予房东或管理员身份。 */
    public void enroll(Enroll input,BusinessActor actor){
        if(!input.agreeRules())throw bad("请确认推广规则");
        db.update("INSERT INTO creator_profile(user_id,display_name,bio,rules_version) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE display_name=VALUES(display_name),bio=VALUES(bio)",actor.userId(),input.displayName().trim(),input.bio().trim(),RULES);
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'CREATOR') ON DUPLICATE KEY UPDATE role=role",actor.userId());
    }

    /** 创作者为当前可出租对象提交一次报价，同UUID同内容返回原报价。 */
    public Cooperation offer(Offer input,BusinessActor actor){
        Instant expiry=input.expiresAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        actor.require("CREATOR");if(input.arrivalFen()<0 || input.dealFen()<0 || input.arrivalFen()+input.dealFen()<=0 || input.arrivalFen()>100000000 || input.dealFen()>100000000)throw bad("请填写有效独立奖励");
        Row unit=lockUnit(input.unitId());
        Row prior=db.one("SELECT * FROM cooperation WHERE creator_user_id=? AND request_id=? FOR UPDATE",actor.userId(),input.requestId().toString());
        if(prior!=null){if(prior.number("unit_id")!=input.unitId() || prior.number("arrival_fen")!=input.arrivalFen() || prior.number("deal_fen")!=input.dealFen() || !prior.time("expires_at").equals(expiry))throw conflict("请求标识已用于不同报价");return cooperation(prior);}
        available(unit);if(self(unit,actor.userId()))throw forbidden();
        Instant now=Instant.now();if(!expiry.isAfter(now) || expiry.isAfter(now.plus(Duration.ofDays(366))))throw bad("授权到期时间须在未来一年内");
        db.update("UPDATE cooperation SET status='EXPIRED',version=version+1 WHERE unit_id=? AND creator_user_id=? AND status IN ('PENDING','ACTIVE') AND expires_at<=UTC_TIMESTAMP(3)",input.unitId(),actor.userId());
        if(db.count("SELECT COUNT(*) FROM cooperation WHERE unit_id=? AND creator_user_id=? AND status IN ('PENDING','ACTIVE')",input.unitId(),actor.userId())>0)throw conflict("请先处理已有合作，改价需重新申请");
        long id=db.insert("INSERT INTO cooperation(unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id) VALUES(?,?,?,?,?,?,?,?)",input.unitId(),unit.number("owner_user_id"),actor.userId(),input.arrivalFen(),input.dealFen(),RULES,Timestamp.from(expiry),input.requestId().toString());
        event(actor,"COOPERATION",id,"OFFER","提交独立到场与成交报价");return cooperation(db.one("SELECT * FROM cooperation WHERE id=?",id));
    }

    /** 房东接受或拒绝报价，接受时固化服务器费率和原报价，禁止自我合作。 */
    public Cooperation decide(long id,Decision input,BusinessActor actor){
        actor.require("OWNER");Row found=requireCooperation(id);Row unit=lockUnit(found.number("unit_id"));Row row=requireCooperation(id);
        if(row.number("owner_user_id")!=actor.userId())throw missing();
        if(row.number("version")!=input.version() || !row.text("status").equals("PENDING"))throw conflict("合作状态已变化");
        if(input.approve()){available(unit);if(self(unit,row.number("creator_user_id")) || expired(row.time("expires_at"),Instant.now()))throw conflict("合作已失效或属于自我推广");}
        db.update("UPDATE cooperation SET status=?,reason=?,accepted_at=?,version=version+1 WHERE id=?",input.approve()?"ACTIVE":"REJECTED",input.reason().trim(),input.approve()?Timestamp.from(Instant.now()):null,id);
        event(actor,"COOPERATION",id,input.approve()?"ACCEPT":"REJECT",input.reason());return cooperation(requireCooperation(id));
    }

    /** 合作双方可取消待处理或已接受授权，仅停止新推广和未接受预约。 */
    public Cooperation revoke(long id,Hide input,BusinessActor actor){
        Row initial=requireCooperation(id);lockUnit(initial.number("unit_id"));Row row=requireCooperation(id);
        if(row.number("owner_user_id")!=actor.userId() && row.number("creator_user_id")!=actor.userId())throw missing();
        if(row.text("status").equals("REVOKED"))return cooperation(row);
        if(row.number("version")!=input.version() || !Set.of("PENDING","ACTIVE").contains(row.text("status")))throw conflict("合作状态已变化");
        db.update("UPDATE cooperation SET status='REVOKED',reason=?,version=version+1 WHERE id=?",input.reason().trim(),id);event(actor,"COOPERATION",id,"REVOKE",input.reason());return cooperation(requireCooperation(id));
    }

    /** 分页读取本人作为房东或创作者的合作，不暴露其他双方的报价。 */
    @Transactional(readOnly=true)
    public PageResult<Cooperation> mine(BusinessActor actor,int page,int size){
        PageResult.validate(page,size);String filter=" FROM cooperation WHERE owner_user_id=? OR creator_user_id=?";
        return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",actor.userId(),actor.userId(),size,(page-1)*size).stream().map(this::cooperation).toList(),page,size,db.count("SELECT COUNT(*)"+filter,actor.userId(),actor.userId()));
    }

    /** 按本人房东或创作者身份分页合作，避免一个多身份账号在两个工作台混看数据。 */
    @Transactional(readOnly=true)
    public PageResult<Cooperation> personalCooperations(BusinessActor actor,String perspective,int page,int size){
        PageResult.validate(page,size);String column=switch(perspective){case "owner"->{actor.require("OWNER");yield "owner_user_id";}case "creator"->{actor.require("CREATOR");yield "creator_user_id";}default->throw bad("合作视角不合法");};
        String filter=" FROM cooperation WHERE "+column+"=?";
        return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",actor.userId(),size,(page-1)*size).stream().map(this::cooperation).toList(),page,size,db.count("SELECT COUNT(*)"+filter,actor.userId()));
    }

    /** 发布纯文字或带一个有效本人合作卡片的图文帖子，图片仅可引用本人公开文件。 */
    public Post publish(PostInput input,BusinessActor actor){
        if(input.cooperationId()!=null){Row row=requireCooperation(input.cooperationId());Row unit=lockUnit(row.number("unit_id"));row=requireCooperation(input.cooperationId());actor.require("CREATOR");if(row.number("creator_user_id")!=actor.userId())throw missing();if(!valid(row,unit))throw conflict("合作或出租对象不可推广");}
        if(input.cooperationId()!=null && input.photoFileIds().isEmpty())throw bad("推广帖至少需要一张图片");
        if(input.cooperationId()==null && (region(input.province()).isEmpty() || region(input.city()).isEmpty() || region(input.district()).isEmpty()))throw bad("请填写帖子所在的省、市、区县");
        for(Long id:input.photoFileIds())files.require(id,actor.userId(),FilePurpose.PUBLIC_IMAGE);
        long id=db.insert("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,cooperation_id) VALUES(?,?,?,?,?)",actor.userId(),input.title().trim(),input.body().trim(),json.writeValueAsString(input.photoFileIds()),input.cooperationId());
        if(input.cooperationId()==null)db.update("INSERT INTO post_region(post_id,province,city,district) VALUES(?,?,?,?)",id,region(input.province()),region(input.city()),region(input.district()));
        event(actor,"POST",id,"PUBLISH","发布内容");return post(id,false);
    }

    /** 作者或管理员隐藏帖子，历史来源留存但不能再用于新的未接受预约。 */
    public void hide(long id,Hide input,BusinessActor actor){
        Row initial=db.one("SELECT * FROM community_post WHERE id=?",id);if(initial==null)throw missing();
        if(initial.nullable("cooperation_id")!=null)lockUnit(requireCooperation(initial.number("cooperation_id")).number("unit_id"));
        Row row=db.one("SELECT * FROM community_post WHERE id=? FOR UPDATE",id);
        if(row.number("author_user_id")!=actor.userId() && !actor.roles().contains("ROLE_ADMIN"))throw missing();
        if(row.text("status").equals("HIDDEN"))return;if(row.number("version")!=input.version())throw conflict("帖子版本已变化");
        db.update("UPDATE community_post SET status='HIDDEN',version=version+1 WHERE id=?",id);event(actor,"POST",id,"HIDE",input.reason());
    }

    /** 公开分页浏览文字内容，搜索限标题和正文，不返回私有住房地址。 */
    @Transactional(readOnly=true)
    public PageResult<Post> browse(String q,int page,int size){
        PageResult.validate(page,size);if(q.length()>100)throw bad("搜索词过长");String filter=" FROM community_post WHERE status='PUBLIC' AND (?='' OR LOCATE(?,title)>0 OR LOCATE(?,body)>0)";
        return new PageResult<>(db.list("SELECT id"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",q,q,q,size,(page-1)*size).stream().map(r->post(r.number("id"),true)).toList(),page,size,db.count("SELECT COUNT(*)"+filter,q,q,q));
    }

    /** 读取帖子详情，隐藏内容仅作者和管理员可在独立管理流程处理。 */
    @Transactional(readOnly=true)
    public Post detail(long id){return post(id,true);}

    /** 本人读取自己发布的全部内容，包括已下架记录；不会根据客户端提供的作者标识查询。 */
    @Transactional(readOnly=true)
    public PageResult<Post> myPosts(BusinessActor actor,int page,int size){
        PageResult.validate(page,size);
        return new PageResult<>(db.list("SELECT id FROM community_post WHERE author_user_id=? ORDER BY id DESC LIMIT ? OFFSET ?",actor.userId(),size,(page-1)*size)
                .stream().map(r->post(r.number("id"),false)).toList(),page,size,
                db.count("SELECT COUNT(*) FROM community_post WHERE author_user_id=?",actor.userId()));
    }

    /** 登录租客主动打开房源卡时记录有效推广来源；自我推广点击不写可结算来源。 */
    public boolean touch(long postId,BusinessActor actor){
        Post post=post(postId,true);if(post.cooperationId()==null)return false;
        Row cooperation=requireCooperation(post.cooperationId());Row unit=lockUnit(cooperation.number("unit_id"));cooperation=requireCooperation(post.cooperationId());
        if(!valid(cooperation,unit) || self(unit,actor.userId()) || cooperation.number("creator_user_id")==actor.userId())return false;
        if(db.count("SELECT COUNT(*) FROM community_post WHERE id=? AND status='PUBLIC'",postId)==0)return false;
        db.insert("INSERT INTO promotion_touch(tenant_user_id,post_id,cooperation_id,unit_id) VALUES(?,?,?,?)",actor.userId(),postId,cooperation.number("id"),cooperation.number("unit_id"));return true;
    }

    /** 在预约创建事务内选择最近60天有效来源，调用方须先锁定该出租对象所属房源。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Source source(long unitId,long tenantId){
        Row row=db.one("SELECT t.id touch_id,t.post_id,c.* FROM promotion_touch t JOIN cooperation c ON c.id=t.cooperation_id JOIN community_post p ON p.id=t.post_id JOIN app_user a ON a.id=c.creator_user_id WHERE t.tenant_user_id=? AND t.unit_id=? AND t.created_at>=UTC_TIMESTAMP(3)-INTERVAL 60 DAY AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND p.status='PUBLIC' AND a.enabled=TRUE AND c.creator_user_id<>? ORDER BY t.created_at DESC,t.id DESC LIMIT 1",tenantId,unitId,tenantId);
        return row==null?null:new Source(row.number("touch_id"),row.number("post_id"),row.number("id"),row.number("creator_user_id"),row.number("arrival_fen"),row.number("deal_fen"),6,row.text("rules_version"));
    }

    /** 接受尚未固定权益的预约前重检原合作和帖子，不切换成之后的其他来源。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean stillValid(Source source,Row unit){if(source==null)return true;Row row=requireCooperation(source.cooperationId());return valid(row,unit) && db.count("SELECT COUNT(*) FROM community_post WHERE id=? AND status='PUBLIC'",source.postId())==1;}

    /** 锁住房源主记录并读取当前版本，供跨模块在固定顺序下校验出租对象。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Row lockUnit(long unitId){
        Row location=db.one("SELECT property_id FROM rental_unit WHERE id=?",unitId);if(location==null)throw missing();
        db.one("SELECT id FROM rental_property WHERE id=? FOR UPDATE",location.number("property_id"));
        Row row=db.one("SELECT p.*,u.id unit_id,r.snapshot_json FROM rental_property p JOIN rental_unit u ON u.property_id=p.id JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number WHERE u.id=?",unitId);if(row==null)throw missing();return row;
    }

    /** 检查当前版本已审核上架且仍包含出租对象，历史删除的房间不能继续推广或预约。 */
    public void available(Row unit){
        var snapshot=json.readTree(unit.text("snapshot_json"));boolean present=false;
        for(var item:snapshot.path("units"))if(item.path("id").asLong()==unit.number("unit_id"))present=true;
        if(!"APPROVED".equals(unit.text("status")) || unit.number("published")==0 || !present)throw conflict("房源未上架、正在复核或出租对象已移除");
        if(db.count("SELECT COUNT(*) FROM lease_intent WHERE unit_id=? AND status='ACTIVE'",unit.number("unit_id"))>0)throw conflict("该出租对象已经出租");
    }

    /** 识别本人账号及关联同一已核实产权人的其他账号，阻止拆账号自我推广。 */
    public boolean self(Row unit,long userId){return unit.number("owner_user_id")==userId || db.count("SELECT COUNT(*) FROM owner_profile WHERE user_id=? AND verified_owner_id=?",userId,unit.number("verified_owner_id"))>0;}

    /** 在业务事务内记录关键操作，不在日志记录Token或私有凭证内容。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void event(BusinessActor actor,String type,long id,String action,String detail){
        boolean system=actor.userId()==0 && actor.roles().equals(Set.of("SYSTEM"));if(actor.userId()<=0 && !system)throw forbidden();
        long event=db.insert("INSERT INTO operation_event(actor_user_id,actor_kind,subject_type,subject_id,action,detail) VALUES(?,?,?,?,?,?)",system?null:actor.userId(),system?"SYSTEM":"USER",type,id,action,detail);
        String sql=switch(type){case "COOPERATION"->"SELECT owner_user_id first_user,creator_user_id second_user FROM cooperation WHERE id=?";case "BOOKING"->"SELECT owner_user_id first_user,tenant_user_id second_user FROM booking WHERE id=?";case "INTENT"->"SELECT owner_user_id first_user,tenant_user_id second_user FROM lease_intent WHERE id=?";case "REWARD"->"SELECT owner_user_id first_user,creator_user_id second_user FROM reward_claim WHERE id=?";case "CONTRACT"->"SELECT owner_user_id first_user,tenant_user_id second_user FROM lease_contract WHERE id=?";case "RENT_BILL"->"SELECT c.owner_user_id first_user,c.tenant_user_id second_user FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id WHERE b.id=?";default->null;};
        if(sql!=null && !action.startsWith("MQ_")){Row row=db.one(sql,id);if(row!=null)for(long user:new HashSet<>(List.of(row.number("first_user"),row.number("second_user"))))if(user!=actor.userId())db.insert("INSERT INTO notification(user_id,event_id,title,subject_type,subject_id) VALUES(?,?,?,?,?)",user,event,switch(type){case "BOOKING"->"看房预约有新进度";case "INTENT"->"成交意向有新进度";case "REWARD"->"推广奖励有新进度";case "CONTRACT"->"合同签约有新进度";case "RENT_BILL"->"租金账单有新进度";default->"推广合作有新进度";},type,id);}
    }

    /** 为数据库补查和奖励任务记录明确的系统操作，不能伪装成房东本人点击。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void systemEvent(String type,long id,String action,String detail){event(new BusinessActor(0,Set.of("SYSTEM")),type,id,action,detail);}

    /** 检查合作期限、账号和当前公开状态，失效只影响新推广。 */
    private boolean valid(Row row,Row unit){try{available(unit);}catch(org.springframework.web.server.ResponseStatusException e){return false;}return !self(unit,row.number("creator_user_id")) && row.text("status").equals("ACTIVE") && !expired(row.time("expires_at"),Instant.now()) && db.count("SELECT COUNT(*) FROM app_user WHERE id=? AND enabled=TRUE",row.number("creator_user_id"))==1;}

    /** 读取合作唯一记录，不接受客户端指定受益人。 */
    private Row requireCooperation(long id){Row row=db.one("SELECT * FROM cooperation WHERE id=?",id);if(row==null)throw missing();return row;}

    /** 根据原报价计算展示费用，过期授权以有效状态展示而不篡改历史。 */
    private Cooperation cooperation(Row row){long arrival=row.number("arrival_fen"),deal=row.number("deal_fen");String status=row.text("status");if(Set.of("ACTIVE","PENDING").contains(status) && expired(row.time("expires_at"),Instant.now()))status="EXPIRED";return new Cooperation(row.number("id"),row.number("unit_id"),row.number("owner_user_id"),row.number("creator_user_id"),arrival,fee(arrival),arrival-fee(arrival),deal,fee(deal),deal-fee(deal),6,row.text("rules_version"),row.time("expires_at"),status,row.number("version"),row.text("reason"));}

    /** 组装公开帖子及动态卡片能力，输出图片ID但不包含合作内部请求标识。 */
    private Post post(long id,boolean publicOnly){
        Row row=db.one("SELECT * FROM community_post WHERE id=?",id);if(row==null || (publicOnly && !row.text("status").equals("PUBLIC")))throw missing();
        Long cooperationId=row.nullable("cooperation_id"),unitId=null,propertyId=null,rent=null;boolean active=false;
        String province="",city="",district="",mode="";
        if(cooperationId!=null){Row c=requireCooperation(cooperationId);unitId=c.number("unit_id");Row unit=db.one("SELECT p.*,u.id unit_id,r.snapshot_json FROM rental_property p JOIN rental_unit u ON u.property_id=p.id JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number WHERE u.id=?",unitId);if(unit!=null){propertyId=unit.number("id");active=valid(c,unit);var snapshot=json.readTree(unit.text("snapshot_json"));var location=snapshot.path("input");province=location.path("province").asText("");city=location.path("city").asText("");district=location.path("district").asText("");mode=unit.text("rental_mode");for(var u:snapshot.path("units"))if(u.path("id").asLong()==unitId && u.has("monthlyRentFen"))rent=u.path("monthlyRentFen").asLong();}}
        else {Row location=db.one("SELECT * FROM post_region WHERE post_id=?",id);if(location!=null){province=location.text("province");city=location.text("city");district=location.text("district");}}
        List<Long> photos=new ArrayList<>();for(var item:json.readTree(row.text("photo_ids_json")))photos.add(item.asLong());
        return new Post(id,row.number("author_user_id"),row.text("title"),row.text("body"),photos,cooperationId,unitId,propertyId,active,row.text("status"),row.number("version"),row.time("created_at"),province,city,district,mode,rent,false,false);
    }

    /** 规范可选地区字段并限制服务层直接调用的长度。 */
    private String region(String value){String text=value==null?"":value.trim();if(text.length()>50)throw bad("地区名称过长");return text;}
}
