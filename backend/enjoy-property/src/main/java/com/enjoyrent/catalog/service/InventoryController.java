package com.enjoyrent.catalog.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.catalog.cache.PropertyCacheKeys;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.transport.*;
import com.enjoyrent.infrastructure.checkpoint.VersionDigest;
import org.springframework.transaction.annotation.Isolation;
import com.enjoyrent.transport.Inventory.*;
import java.util.*;
import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 只有本服务持有出租对象的裁决锁。查证、提交和释放都复用原操作号。 */
@RestController
@RequiredArgsConstructor
@Transactional(readOnly=true)
public class InventoryController {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final HomeFacts facts;
    private final BusinessCache cache;
    private static final String ROWS="""
            SELECT p.id,p.owner_user_id,p.verified_owner_id,p.version,p.revision_number,p.rental_mode,p.updated_at,
                CASE WHEN p.published AND p.status='APPROVED' THEN r.snapshot_json ELSE NULL END AS doc
            FROM rental_property p JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            """;

    @PostMapping("/internal/overview")
    public long[] overview(){
        InternalClient.require("user");
        if(!Delegation.actor().roles().contains("ADMIN"))throw forbidden();
        return new long[]{db.count("SELECT COUNT(*) FROM rental_property WHERE status='PENDING'"),
                db.count("SELECT COUNT(*) FROM rental_property WHERE published=TRUE AND status='APPROVED'")};
    }
    /** 只读同一已提交快照。未公开行仍贡献版本，避免撤回在切换时丢失。 */
    @PostMapping("/internal/search/boundary")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Display.IndexBoundary boundary() {
        InternalClient.require("search");
        long position=db.count("SELECT COALESCE(MAX(id),0) FROM domain_event_outbox");
        var versions=VersionDigest.measure(after -> db.list("""
                SELECT u.id object_id,p.version FROM rental_unit u
                JOIN rental_property p ON p.id=u.property_id
                WHERE u.id>? ORDER BY u.id LIMIT 1024
                """, after));
        return new Display.IndexBoundary(position,versions);
    }

    @PostMapping("/internal/inventory/page")
    public List<Listing> page(@RequestBody Display.Page p) {
        InternalClient.require("promotion","trade","search");
        if(p.after()<0 || p.limit()<1 || p.limit()>250)throw bad("分页参数无效");
        return project(db.list(ROWS+" WHERE p.id>? ORDER BY p.id LIMIT ?",p.after(),p.limit()));
    }
    @PostMapping("/internal/inventory/homes")
    public List<Listing> homes(@RequestBody Display.Keys k) {
        InternalClient.require("promotion","trade","search","message");
        if(k.ids().isEmpty())return List.of();
        return project(db.list(ROWS+" WHERE p.id IN ("+slots(k.ids().size())+") ORDER BY p.id",k.ids().toArray()));
    }
    @PostMapping("/internal/inventory/units")
    public List<Listing> units(@RequestBody Display.Keys k) {
        InternalClient.require("promotion","trade","search");
        if(k.ids().isEmpty())return List.of();
        return project(db.list(ROWS+" WHERE p.id IN (SELECT property_id FROM rental_unit WHERE id IN ("+
                slots(k.ids().size())+")) ORDER BY p.id",k.ids().toArray()));
    }
    private String slots(int count){return String.join(",",Collections.nCopies(count,"?"));}
    private List<Listing> project(List<Row> rows) {
        if(rows.isEmpty())return List.of();
        boolean confidential=Set.of("trade","promotion").contains(Delegation.current().source());
        var ids=rows.stream().map(r->r.number("id")).toArray();
        var rented=new HashMap<Long,List<Long>>();
        var units=new HashMap<Long,List<Long>>();
        for(Row u:db.list("""
                SELECT u.property_id,u.id,EXISTS(SELECT 1 FROM unit_decision d WHERE d.unit_id=u.id
                  AND d.purpose='LEASE' AND d.phase<>'RELEASED') occupied
                FROM rental_unit u WHERE u.property_id IN (
                """+slots(ids.length)+") ORDER BY u.id",ids)){
            long id=u.number("property_id"),uid=u.number("id");
            units.computeIfAbsent(id,x->new ArrayList<>()).add(uid);
            if(u.number("occupied")!=0)rented.computeIfAbsent(id,x->new ArrayList<>()).add(uid);
        }
        return rows.stream().map(r->{
            long id=r.number("id");
            String safe=null;
            if(r.text("doc")!=null){
                var raw=json.readTree(r.text("doc"));
                var out=json.createObjectNode();
                var input=out.putObject("input");
                for(String field:List.of("title","rentalMode","province","city","district","community","description","photoFileIds"))
                    input.set(field,raw.path("input").path(field));
                // Permit exact lookup of the reviewed public community only. No street or private address.
                if (confidential) {
                    var ref=PublicEntrance.reference(id,r.number("version"),input);
                    if(ref!=null)input.put("publicPlaceId",ref);
                }
                out.set("units",raw.get("units"));
                safe=json.writeValueAsString(out);
            }
            return new Listing(id,r.number("owner_user_id"),confidential?r.number("verified_owner_id"):null,
                    r.number("version"),(int)r.number("revision_number"),safe!=null,r.text("rental_mode"),safe,
                    units.getOrDefault(id,List.of()),rented.getOrDefault(id,List.of()),r.time("updated_at"));
        }).toList();
    }

    private long resolve(long unit) {
        var r=db.one("SELECT property_id FROM rental_unit WHERE id=?",unit);
        if(r==null)throw missing();
        return r.number("property_id");
    }
    private Result state(String operation,boolean lock) {
        Row row=db.one("SELECT * FROM unit_decision WHERE operation_id=?"+(lock?" FOR UPDATE":""),operation);
        return row==null?null:new Result(operation,row.text("phase"),row.number("unit_id"),row.number("requester"),
                row.text("purpose"),row.number("revision"));
    }
    @PostMapping("/internal/inventory/ids")
    public List<Long> ids(@RequestBody Display.Page p){
        InternalClient.require("trade");
        if(p.after()<0 || p.limit()<1 || p.limit()>250)throw bad("分页参数无效");
        return db.list("SELECT id FROM rental_unit WHERE id>? ORDER BY id LIMIT ?",p.after(),p.limit())
                .stream().map(row->row.number("id")).toList();
    }
    @PostMapping("/internal/inventory/unit-page")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public UnitPage unitPage(@RequestBody Display.Page p){
        InternalClient.require("trade");
        var batch=ids(p);
        return new UnitPage(batch,units(new Display.Keys(batch)));
    }
    @PostMapping("/internal/inventory/address")
    public Address address(@RequestBody Lookup q){
        InternalClient.require("trade");
        Result r=state(q.operation(),false);
        if(r==null || !r.phase().equals("HELD") || !r.purpose().equals("BOOK")
                || r.actor()!=Delegation.actor().id())throw forbidden();
        Row row=db.one(ROWS+" WHERE p.id=?",resolve(r.unit()));
        if(row==null || row.text("doc")==null || row.number("version")!=r.version())throw conflict("房源已变更");
        return new Address(json.readTree(row.text("doc")).path("input").path("address").asString(""));
    }
    @PostMapping("/internal/inventory/abort")
    @Transactional
    public Result abort(@RequestBody Order order){
        InternalClient.require("trade");
        long id=resolve(order.unit());
        db.one("SELECT id FROM rental_property WHERE id=? FOR UPDATE",id);
        Result row=state(order.operation(),true);
        if(row==null){
            db.update("""
                INSERT INTO unit_decision(operation_id,unit_id,property_id,requester,purpose,phase,revision)
                VALUES(?,?,?,?,?,'RELEASED',?)
                """,order.operation(),order.unit(),id,order.actor(),order.purpose(),order.version());
        }else{
            if(row.unit()!=order.unit() || row.actor()!=order.actor() || row.version()!=order.version()
                    || !row.purpose().equals(order.purpose()))throw conflict("业务号与原预留不符");
            if(row.phase().equals("ACTIVE"))throw conflict("已确认的占用请走正常结束流程");
            if(row.phase().equals("HELD")){
                db.update("UPDATE unit_decision SET phase='RELEASED' WHERE operation_id=?",order.operation());
                if(row.purpose().equals("LEASE"))changed(id);
            }
        }
        return state(order.operation(),true);
    }
    @PostMapping("/internal/inventory/status")
    public Result state(@RequestBody Lookup query) {
        InternalClient.require("trade");
        Result result=state(query.operation(),false);
        if(result==null)throw missing();
        return result;
    }
    @Transactional
    @PostMapping("/internal/inventory/hold")
    public Result hold(@RequestBody Order order) {
        InternalClient.require("trade");
        if(order.actor()<=0 || !order.operation().matches("[A-Za-z0-9._:-]{1,96}") ||
                !Set.of("BOOK","LEASE","INTENT","CHANGE").contains(order.purpose()))throw bad("交易预留参数无效");
        long id=resolve(order.unit());
        Row p=db.one(ROWS+" WHERE p.id=? FOR UPDATE",id);
        Result previous=state(order.operation(),true);
        if(previous!=null){
            if(previous.unit()!=order.unit() || previous.actor()!=order.actor() ||
               !previous.purpose().equals(order.purpose()) || previous.version()!=order.version())
                throw conflict("预留号已用于其他请求");
            return previous;
        }
        if(p==null || p.text("doc")==null || p.number("version")!=order.version())throw conflict("房源状态或价格已变化");
        boolean hasUnit=false;
        for(var unit:json.readTree(p.text("doc")).path("units")){
            if(unit.path("id").asLong()==order.unit())hasUnit=true;
        }
        if(!hasUnit)throw conflict("该单元已下架");
        if(db.one("""
            SELECT operation_id FROM unit_decision WHERE unit_id=? AND phase<>'RELEASED'
              AND (purpose='LEASE' OR (?='LEASE' AND phase='HELD')) LIMIT 1 FOR UPDATE
            """,order.unit(),order.purpose())!=null)throw conflict("出租单元已出租或正在确认");
        db.update("""
            INSERT INTO unit_decision(operation_id,unit_id,property_id,requester,purpose,phase,revision)
            VALUES(?,?,?,?,?,'HELD',?)
            """,order.operation(),order.unit(),id,order.actor(),order.purpose(),order.version());
        if("LEASE".equals(order.purpose()))changed(id);
        return state(order.operation(),true);
    }
    @PostMapping("/internal/inventory/finish")
    @Transactional
    public Result finish(@RequestBody Finish cmd) {
        InternalClient.require("trade");
        if(cmd.sequence()<=0)throw bad("缺少占用确认序号");
        Result read=state(cmd.operation(),false);
        if(read==null)throw missing();
        long id=resolve(read.unit());
        db.one("SELECT id FROM rental_property WHERE id=? FOR UPDATE",id);
        Result now=state(cmd.operation(),true);
        if(now.phase().equals("RELEASED"))return now;
        String phase=cmd.commit()?"ACTIVE":"RELEASED";
        db.update((db.postgres()
                ? "INSERT INTO unit_confirmation(operation_id,sequence_no) VALUES(?,0) ON CONFLICT(operation_id) DO NOTHING"
                : "INSERT IGNORE INTO unit_confirmation(operation_id,sequence_no) VALUES(?,0)"),cmd.operation());
        if(db.update("UPDATE unit_confirmation SET sequence_no=? WHERE operation_id=? AND sequence_no<?",
                cmd.sequence(),cmd.operation(),cmd.sequence())==0){
            long seen=db.count("SELECT sequence_no FROM unit_confirmation WHERE operation_id=?",cmd.operation());
            if(seen==cmd.sequence() && (!now.phase().equals(phase) ||
                    db.count((db.postgres()
                ? "SELECT COUNT(*) FROM unit_decision WHERE operation_id=? AND expires_at IS NOT DISTINCT FROM ?"
                : "SELECT COUNT(*) FROM unit_decision WHERE operation_id=? AND expires_at <=> ?"),
                        cmd.operation(),cmd.until()==null?null:Timestamp.from(cmd.until()))!=1))
                throw conflict("同序号的占用确认参数冲突");
            return now;
        }
        if(cmd.until()!=null && !now.purpose().equals("BOOK"))throw bad("仅预约可设置保护期");
        db.update("UPDATE unit_decision SET phase=?,expires_at=? WHERE operation_id=?",phase,
                cmd.until()==null?null:Timestamp.from(cmd.until()),cmd.operation());
        if("LEASE".equals(now.purpose()) && !cmd.commit())changed(id);
        return state(cmd.operation(),true);
    }
    private void changed(long property){
        db.update("UPDATE rental_property SET version=version+1 WHERE id=?",property);
        facts.publish(property);
        cache.invalidateAfterCommit(PropertyCacheKeys.publicContent(property),
                db.count("SELECT version FROM rental_property WHERE id=?",property));
    }
}
