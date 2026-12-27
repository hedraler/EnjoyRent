package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.promotion.mapper.PromotionContextMapper;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.PromotionCardRecord.Card;
import com.enjoyrent.promotion.model.RentalUnitContext;
import com.enjoyrent.promotion.model.UnitUnavailableReason;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 推广和预约共用的出租对象规则服务，负责房源锁顺序、当前版本可用性及同产权人检查。合作有效性检查复用这些规则。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PromotionContextService {

    private final PromotionContextMapper mapper;
    private final com.enjoyrent.promotion.Listings listings;
    private final ObjectMapper json;

    /** 先定位所属房源，再锁主记录并重新读取当前版本；必须加入调用方业务事务。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public RentalUnitContext lockUnit(long unitId) {
        Long propertyId = mapper.propertyId(unitId);
        if (propertyId == null) {
            throw missing();
        }
        mapper.lockProperty(propertyId);
        RentalUnitContext unit = mapper.findUnit(unitId);
        if (unit == null) {
            throw missing();
        }
        return unit;
    }

    /** 读取出租对象的当前版本供公开卡片组装，缺失返回空值。 */
    @Transactional(readOnly = true)
    public RentalUnitContext findUnit(long unitId) {
        return mapper.findUnit(unitId);
    }

    /** 仅使用列表已筛选出的合作编号组装卡片，普通帖和空页无需访问合作表。 */
    @Transactional(readOnly = true)
    Map<Long, Card> cards(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Card> cards = new HashMap<>();
        var rows = mapper.cards(ids);
        var current = listings.latest(rows.stream().map(RentalUnitContext::getId)
                .filter(java.util.Objects::nonNull).distinct().toList());
        for (var row : rows) {
            var home = row.getId() == null ? null : current.get(row.getId());
            boolean matched = home != null && home.owner() == row.getOwnerUserId()
                    && java.util.Objects.equals(home.ownerRef(), row.getVerifiedOwnerId());
            boolean visible = matched && home.visible();
            row.setPublished(visible);
            row.setStatus(visible ? "APPROVED" : "HIDDEN");
            row.setSnapshotJson(visible ? home.snapshot() : null);
            row.setRentalMode(visible ? home.rentalMode() : null);
            row.setRented(visible && home.occupied().contains(row.getUnitId()));
            var snapshot = visible ? json.readTree(home.snapshot()) : null;
            var reason = unavailableReason(matched ? row : null, () -> snapshot, row::isRented);
            if (reason == UnitUnavailableReason.UNIT_MISSING) row.setSnapshotJson(null);
            var status = authorizationStatus(row.getCooperationStatus(), row.getExpiresAt());
            boolean publishable = publishable(reason,
                    () -> self(row, row.getCreatorUserId(), row::isRelatedOwner),
                    () -> status, row::isCreatorEnabled);
            cards.put(row.getCooperationId(), new Card(row, row.getSnapshotJson() == null ? null : snapshot, reason, status, publishable));
        }
        return cards;
    }

    /** 仅当前公开版本中的单元可推广；返回 null 表示可用。 */
    @Transactional(readOnly = true)
    public UnitUnavailableReason unavailableReason(RentalUnitContext unit) {
        return unavailableReason(unit, () -> json.readTree(unit.getSnapshotJson()),
                () -> mapper.activeLeases(unit.getUnitId()) > 0);
    }

    /** 共用单元可用性规则。写入时按原顺序重查租约，列表只读取当页已经获得的快照及租赁标记。 */
    private UnitUnavailableReason unavailableReason(
            RentalUnitContext unit, Supplier<JsonNode> snapshot, BooleanSupplier rented) {
        if (unit == null) {
            return UnitUnavailableReason.UNIT_MISSING;
        }
        if (!"APPROVED".equals(unit.getStatus()) || !Boolean.TRUE.equals(unit.getPublished())) {
            return UnitUnavailableReason.NOT_LISTED;
        }
        return UnitUnavailableReason.forSnapshot(snapshot.get(), unit.getUnitId(), rented);
    }

    /** 报价、接受合作及预约等写入入口仍须拒绝不可用的单元。 */
    public void available(RentalUnitContext unit) {
        if(unit==null)throw missing();
        var reason = unavailableReason(unit);
        if (reason != null) {
            throw conflict(reason.conflictMessage());
        }
    }

    /** 识别本人房东账号及关联同一已核实产权人的其他账号。 */
    public boolean self(RentalUnitContext unit, long userId) {
        return self(unit, userId, () -> mapper.sameOwner(userId, unit.getVerifiedOwnerId()) > 0);
    }

    /** 产权关联按需读取，直接拥有房源的账号无需再查询产权档案。 */
    private boolean self(RentalUnitContext unit, long userId, BooleanSupplier relatedOwner) {
        return unit.getOwnerUserId() == userId || relatedOwner.getAsBoolean();
    }

    /** 报价与帖子卡片使用同一截止时间判定规则，历史终态保持不变。 */
    static String authorizationStatus(String status, Instant expiresAt) {
        if (("ACTIVE".equals(status) || "PENDING".equals(status)) && expired(expiresAt, Instant.now())) {
            return "EXPIRED";
        }
        return status;
    }

    /** 检查出租对象、合作期限和创作者状态，失效仅影响新推广。 */
    public boolean valid(CooperationRecord cooperation, RentalUnitContext unit) {
        return publishable(unavailableReason(unit),
                () -> self(unit, cooperation.getCreatorUserId()),
                () -> authorizationStatus(cooperation.getStatus(), cooperation.getExpiresAt()),
                () -> mapper.enabledUser(cooperation.getCreatorUserId()) == 1);
    }

    /** 列表使用批量读取的数据，写入仍按房源、产权、期限、账号顺序逐项复核。 */
    private boolean publishable(
            UnitUnavailableReason reason, BooleanSupplier self, Supplier<String> status, BooleanSupplier enabled) {
        return reason == null && !self.getAsBoolean() && "ACTIVE".equals(status.get()) && enabled.getAsBoolean();
    }
}
