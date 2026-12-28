package com.enjoyrent.agent;

import com.enjoyrent.booking.service.TradeDirectory;
import com.enjoyrent.common.business.PublicRental;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.UnitPage;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.enjoyrent.common.business.RentalAttributes;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static com.enjoyrent.common.business.BusinessRules.bad;

/**
 * 对话检索的只读目录。只投影当前已审核上架快照中的出租单元，不需要推广帖，
 * 不走会写入浏览或触达记录的详情接口。目录和批量复查使用同一条可见性规则。
 */
@Service
@RequiredArgsConstructor

public class AssistantCatalog {
    private final TradeDirectory directory;
    private final ObjectMapper json;
    private static final int PAGE_SIZE=100;

    /** 只传公开资料，缺失的独卫、朝向和图片不推断。版本使用房源的乐观锁版本。 */
    public record Unit(long propertyId, long unitId, long revision, String title, String unitName,
                       String city, String district, String community, String rentalMode,
                       long monthlyRentFen, BigDecimal area, String facing, Boolean bath,
                       String description, Long photoFileId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) RentalAttributes attributes) {}

    /** 键集分页，即使一页内都是已撤销单元，也继续扫描后续编号。 */
    public record Inventory(List<Unit> items, Long next) {}

    /** 已下架或不再公开的单元不携带原有资料。 */
    public record Check(long unitId, String availability, Unit unit, String publicPlaceId) {
        Check(long unitId, String availability, Unit unit) { this(unitId,availability,unit,null); }
    }

    /** 主键游标限定单次扫描量，可租单元按稳定的单元编号给出。 */
    public Inventory inventory(long after, BusinessActor actor) {
        if (after < 0) throw bad("请检查房源分页位置");
        var page=unitPage(after);
        var ids=page.ids();
        if(ids.isEmpty())return new Inventory(List.of(),null);
        var result=project(ids,page.homes(),actor.userId(),owner(actor)).stream()
                .map(Check::unit).filter(Objects::nonNull).toList();
        return new Inventory(result,ids.size()==PAGE_SIZE?ids.getLast():null);
    }

    public List<Check> check(List<Long> ids,BusinessActor actor){
        if(ids.isEmpty() || ids.size()>20 || new HashSet<>(ids).size()!=ids.size()
                || ids.stream().anyMatch(id->id==null || id<=0))throw bad("请检查出租单元编号");
        return select(ids,actor);
    }

    /** 管理员授权的共享公开快照不带看房人身份。下架、出租或换型后仅传编号和版本。 */
    public record Change(long unitId,long revision,Unit unit) {}
    public record IndexPage(List<Change> items,Long next){}
    public IndexPage snapshot(long after,BusinessActor actor){
        actor.require("ADMIN");
        if(after<0)throw bad("分页位置无效");
        var page=unitPage(after);
        var ids=page.ids();
        if(ids.isEmpty())return new IndexPage(List.of(),null);
        var sources=page.homes();
        var versions=new HashMap<Long,Long>();
        for(var home:sources)for(long unit:home.units())versions.put(unit,home.version());
        var rows=project(ids,sources,0,null).stream()
                .map(r->new Change(r.unitId(),Objects.requireNonNull(versions.get(r.unitId())),r.unit()))
                .toList();
        return new IndexPage(rows,ids.size()==PAGE_SIZE?ids.getLast():null);
    }

    private UnitPage unitPage(long after){
        var page=directory.inventory("unit-page",new Display.Page(after,PAGE_SIZE),UnitPage.class);
        if(page.ids().size()>PAGE_SIZE || !page.ids().isEmpty() && page.ids().getFirst()<=after)
            throw new IllegalStateException("出租单元游标未前进");
        return page;
    }

    private Long owner(BusinessActor actor){
        var owner=directory.call("user","/internal/users/owner",actor.userId(),PublicIdentity.Owner.class);
        if(owner.userId()!=actor.userId())throw new IllegalStateException("产权人核对不一致");
        return owner.verifiedId();
    }
    private List<Check> select(List<Long> ids,BusinessActor actor){
        actor.require("TENANT");
        var context=Delegation.current();
        if (context.actor().id()!=actor.userId()) throw new SecurityException("租客身份不一致");
        // The second read must not escape the transaction guard on the caller.
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("跨服务预检必须在交易事务外调用");
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var identity=workers.submit(() -> {
                try {
                    Delegation.start(context);
                    return owner(actor);
                } finally {
                    Delegation.finish();
                }
            });
            try {
                var homes=List.of(directory.units(ids));
                return project(ids,homes,actor.userId(),identity.get(4200,TimeUnit.MILLISECONDS));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (TimeoutException ex) {
                throw unavailable();
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof RuntimeException failure) throw failure;
                throw unavailable();
            } finally {
                identity.cancel(true);
            }
        }
    }
    private static ResponseStatusException unavailable(){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"暂时无法核实房源可见性");
    }

    private List<Check> project(List<Long> ids,List<com.enjoyrent.transport.Inventory.Listing> listings,
                                long visitor,Long owner){
        Map<Long,Check> found=new HashMap<>();
        for(var home:listings){
            if(!home.visible() || home.owner()==visitor || (owner!=null && Objects.equals(owner,home.ownerRef())))continue;
            for(long id:home.occupied())if(ids.contains(id))found.put(id,new Check(id,"RENTED",null));
            for(var row:PublicRental.available(json,home,ids).values()){
                var unit=new Unit(row.propertyId(),row.unitId(),row.revision(),row.title(),row.unitName(),
                        row.city(),row.district(),row.community(),row.rentalMode(),row.monthlyRentFen(),
                        row.area(),row.facing(),row.bath(),row.description(),row.photoFileId(),row.attributes());
                String place=json.readTree(home.snapshot()).path("input").path("publicPlaceId").asString("");
                String expected="hz-"+home.id()+"-v"+home.version();
                found.put(row.unitId(),new Check(row.unitId(),"AVAILABLE",unit,
                        expected.equals(place) ? place : null));
            }
        }
        return ids.stream().map(id->found.getOrDefault(id,new Check(id,"OFFLINE",null))).toList();
    }
}
