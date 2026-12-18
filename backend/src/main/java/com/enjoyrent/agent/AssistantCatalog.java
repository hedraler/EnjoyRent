package com.enjoyrent.agent;

import com.enjoyrent.catalog.dto.CatalogContracts.Snapshot;
import com.enjoyrent.catalog.dto.CatalogContracts.FacilityUse;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.*;

import static com.enjoyrent.common.business.BusinessRules.bad;

/**
 * 对话检索的只读目录。只投影当前已审核上架快照中的出租单元，不需要推广帖，
 * 不走会写入浏览或触达记录的详情接口。目录和批量复查使用同一条可见性规则。
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AssistantCatalog {
    private final BusinessStore db;
    private final ObjectMapper json;
    private static final int PAGE_SIZE = 100;
    private static final String CURRENT = """
            SELECT u.id AS unit_id, p.id, p.version, r.snapshot_json,
                EXISTS (SELECT 1 FROM lease_intent l WHERE l.unit_id=u.id AND l.status='ACTIVE') AS rented
            FROM rental_unit u JOIN rental_property p ON p.id=u.property_id
            JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE p.published=TRUE AND p.status='APPROVED' AND p.owner_user_id<>?
              AND NOT EXISTS (SELECT 1 FROM owner_profile o
                WHERE o.user_id=? AND o.verified_owner_id=p.verified_owner_id)
            """;

    /** 只传公开资料，缺失的独卫、朝向和图片不推断。版本使用房源的乐观锁版本。 */
    public record Unit(long propertyId, long unitId, long revision, String title, String unitName,
                       String city, String district, String community, String rentalMode,
                       long monthlyRentFen, BigDecimal area, String facing, Boolean bath,
                       String description, Long photoFileId) {}

    /** 键集分页，即使一页内都是已撤销单元，也继续扫描后续编号。 */
    public record Inventory(List<Unit> items, Long next) {}

    /** 已下架或不再公开的单元不携带原有资料。 */
    public record Check(long unitId, String availability, Unit unit) {}

    /** 主键游标限定单次扫描量，可租单元按稳定的单元编号给出。 */
    public Inventory inventory(long after, BusinessActor actor) {
        if (after < 0) throw bad("请检查房源分页位置");
        var rows = db.list(CURRENT + " AND u.id>? ORDER BY u.id LIMIT ?",
                actor.userId(), actor.userId(), after, PAGE_SIZE);
        var units = rows.stream().map(this::project).map(Check::unit).filter(Objects::nonNull).toList();
        return new Inventory(units, rows.size() == PAGE_SIZE ? rows.getLast().number("unit_id") : null);
    }

    /** 主库一次复核整批，结果保持请求顺序，对下架、移除、已出租分别给出安全状态。 */
    public List<Check> check(List<Long> ids, BusinessActor actor) {
        if (ids.isEmpty() || ids.size() > 20 || new HashSet<>(ids).size() != ids.size()
                || ids.stream().anyMatch(id -> id == null || id <= 0)) throw bad("请检查出租单元编号");
        List<Object> params = new ArrayList<>(List.of(actor.userId(), actor.userId()));
        params.addAll(ids);
        String sql = CURRENT + " AND u.id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")";
        Map<Long, Check> results = new HashMap<>();
        for (var row : db.list(sql, params.toArray())) {
            var item = project(row);
            results.put(item.unitId(), item);
        }
        return ids.stream().map(id -> results.getOrDefault(id, new Check(id, "OFFLINE", null))).toList();
    }

    /** 稳定编号必须仍在当前版本的 units 中。分间优先使用本房间图片及描述。 */
    private Check project(BusinessStore.Row row) {
        long id = row.number("unit_id");
        var snapshot = json.readValue(row.text("snapshot_json"), Snapshot.class);
        var input = snapshot.input();
        var unit = snapshot.units().stream().filter(item -> item.id() == id).findFirst().orElse(null);
        if (unit == null) return new Check(id, "OFFLINE", null);
        if (row.number("rented") != 0) return new Check(id, "RENTED", null);
        var details = unit.details();
        var photos = details == null ? null : details.photoFileIds();
        if (photos == null || photos.isEmpty()) photos = input.photoFileIds();
        String description = details == null ? null : details.description();
        if (description == null || description.isBlank()) description = input.description();
        var data = new Unit(row.number("id"), id, row.number("version"), input.title(), unit.name(),
                input.city(), input.district(), input.community(), input.rentalMode().name(),
                unit.monthlyRentFen(), unit.area(), details == null ? null : details.orientation(),
                details == null || details.toilet() == null ? null : details.toilet() == FacilityUse.PRIVATE,
                description, photos == null || photos.isEmpty() ? null : photos.getFirst());
        return new Check(id, "AVAILABLE", data);
    }
}
