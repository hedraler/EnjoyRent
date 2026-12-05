package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.promotion.mapper.PromotionContextMapper;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import com.enjoyrent.promotion.model.UnitUnavailableReason;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

/** 推广和预约共用的出租对象规则服务，负责房源锁顺序、当前版本可用性及同产权人检查。合作有效性检查复用这些规则。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PromotionContextService {

    private final PromotionContextMapper mapper;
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

    /** 仅当前公开版本中的单元可推广；返回 null 表示可用。 */
    @Transactional(readOnly = true)
    public UnitUnavailableReason unavailableReason(RentalUnitContext unit) {
        if (unit == null) {
            return UnitUnavailableReason.UNIT_MISSING;
        }
        if (!"APPROVED".equals(unit.getStatus()) || !Boolean.TRUE.equals(unit.getPublished())) {
            return UnitUnavailableReason.NOT_LISTED;
        }
        for (var item : json.readTree(unit.getSnapshotJson()).path("units")) {
            if (item.path("id").asLong() == unit.getUnitId()) {
                return mapper.activeLeases(unit.getUnitId()) > 0 ? UnitUnavailableReason.RENTED : null;
            }
        }
        return UnitUnavailableReason.UNIT_MISSING;
    }

    /** 报价、接受合作及预约等写入入口仍须拒绝不可用的单元。 */
    public void available(RentalUnitContext unit) {
        var reason = unavailableReason(unit);
        if (reason != null) throw conflict(reason.conflictMessage());
    }

    /** 识别本人房东账号及关联同一已核实产权人的其他账号。 */
    public boolean self(RentalUnitContext unit, long userId) {
        return unit.getOwnerUserId() == userId
                || mapper.sameOwner(userId, unit.getVerifiedOwnerId()) > 0;
    }

    /** 检查出租对象、合作期限和创作者状态，失效仅影响新推广。 */
    public boolean valid(CooperationRecord cooperation, RentalUnitContext unit) {
        return unavailableReason(unit) == null
                && !self(unit, cooperation.getCreatorUserId())
                && cooperation.getStatus().equals("ACTIVE")
                && !expired(cooperation.getExpiresAt(), Instant.now())
                && mapper.enabledUser(cooperation.getCreatorUserId()) == 1;
    }
}
