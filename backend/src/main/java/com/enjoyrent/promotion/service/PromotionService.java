package com.enjoyrent.promotion.service;

import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.model.RentalUnitContext;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.Map;

/** 推广模块的统一业务门面，向预约、合同及用户工作台保留稳定调用入口。具体业务委托职责服务，旧行对象仅在此边界转换。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PromotionService {

    public static final String RULES = CooperationService.RULES;

    private final CooperationService cooperations;
    private final CommunityPostService posts;
    private final PromotionSourceService sources;
    private final PromotionContextService context;
    private final PromotionEventService events;
    @Autowired(required=false)
    private PostRankEvents rank;

    /** 出租单元的可推广状态变更时，在业务事务中同步记录排序刷新需求。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void unitEligibilityChanged(long unitId) {
        if (rank != null) {
            rank.unitChanged(unitId);
        }
    }

    /** 提交或幂等读取合作报价。 */
    public Cooperation offer(Offer input, BusinessActor actor) {
        return cooperations.offer(input, actor);
    }

    /** 由房东接受或拒绝合作报价。 */
    public Cooperation decide(long id, Decision input, BusinessActor actor) {
        return cooperations.decide(id, input, actor);
    }

    /** 由合作双方撤销授权。 */
    public Cooperation revoke(long id, Hide input, BusinessActor actor) {
        return cooperations.revoke(id, input, actor);
    }

    /** 分页读取本人参与的合作。 */
    @Transactional(readOnly = true)
    public PageResult<Cooperation> mine(BusinessActor actor, int page, int size) {
        return cooperations.mine(actor, page, size);
    }

    /** 按本人身份视角分页读取合作。 */
    @Transactional(readOnly = true)
    public PageResult<Cooperation> personalCooperations(
            BusinessActor actor, String perspective, int page, int size) {
        return cooperations.personalCooperations(actor, perspective, page, size);
    }

    /** 发布普通帖子或有效合作卡片帖。 */
    public Post publish(PostInput input, BusinessActor actor) {
        return posts.publish(input, actor);
    }

    /** 按作者或管理员权限隐藏帖子。 */
    public void hide(long id, Hide input, BusinessActor actor) {
        posts.hide(id, input, actor);
    }

    /** 分页浏览公开帖子。 */
    @Transactional(readOnly = true)
    public PageResult<Post> browse(String keyword, int page, int size) {
        return posts.browse(keyword, page, size);
    }

    /** 读取公开帖子详情。 */
    @Transactional(readOnly = true)
    public Post detail(long id) {
        return posts.detail(id);
    }

    /** 按登录人分页读取仍对外可见的帖子收藏。 */
    @Transactional(readOnly = true)
    public PageResult<Post> favorites(BusinessActor actor, int page, int size) {
        return posts.favorites(actor, page, size);
    }

    /** 分页读取本人发布的全部帖子。 */
    @Transactional(readOnly = true)
    public PageResult<Post> myPosts(BusinessActor actor, int page, int size) {
        return posts.myPosts(actor, page, size);
    }

    /** 将登录用户的有效卡片访问记录为推广来源。 */
    public boolean touch(long postId, BusinessActor actor) {
        return sources.touch(postId, actor);
    }

    /** 在预约现有事务及房源锁下固定最近有效来源。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Source source(long unitId, long tenantId) {
        return sources.source(unitId, tenantId);
    }

    /** 接受预约前重检原来源，兼容预约模块持有的行对象。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean stillValid(Source source, Row unit) {
        if (source == null) {
            return true;
        }
        return sources.stillValid(source, fromRow(unit));
    }

    /** 锁住房源并向现有预约调用方提供兼容的当前版本行对象。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Row lockUnit(long unitId) {
        return toRow(context.lockUnit(unitId));
    }

    /** 校验现有调用方传入的出租对象仍然可出租。 */
    public void available(Row unit) {
        context.available(fromRow(unit));
    }

    /** 按房东账号及稳定产权人关联识别自我推广。 */
    public boolean self(Row unit, long userId) {
        return context.self(fromRow(unit), userId);
    }

    /** 在原业务事务内保存操作审计及必要通知。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void event(BusinessActor actor, String type, long id, String action, String detail) {
        events.event(actor, type, id, action, detail);
    }

    /** 在原业务事务内保存明确的系统操作。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void systemEvent(String type, long id, String action, String detail) {
        events.systemEvent(type, id, action, detail);
    }

    /** 将旧调用方已有的房源数据适配为推广模块内部强类型上下文。 */
    private RentalUnitContext fromRow(Row row) {
        RentalUnitContext unit = new RentalUnitContext();
        unit.setId(row.nullable("id"));
        unit.setUnitId(row.nullable("unit_id"));
        unit.setOwnerUserId(row.nullable("owner_user_id"));
        unit.setVerifiedOwnerId(row.nullable("verified_owner_id"));
        unit.setStatus(row.text("status"));
        Long published = row.nullable("published");
        unit.setPublished(published == null ? null : published != 0);
        unit.setSnapshotJson(row.text("snapshot_json"));
        return unit;
    }

    /** 保留原房源行字段及时间表示，避免跨模块改变既有读取约定。 */
    private Row toRow(RentalUnitContext unit) {
        Map<String, Object> values = new HashMap<>();
        values.put("id", unit.getId());
        values.put("unit_id", unit.getUnitId());
        values.put("owner_user_id", unit.getOwnerUserId());
        values.put("verified_owner_id", unit.getVerifiedOwnerId());
        values.put("rental_mode", unit.getRentalMode());
        values.put("address_key", unit.getAddressKey());
        values.put("status", unit.getStatus());
        values.put("published", unit.getPublished());
        values.put("version", unit.getVersion());
        values.put("revision_number", unit.getRevisionNumber());
        values.put("snapshot_json", unit.getSnapshotJson());
        values.put(
                "created_at",
                unit.getCreatedAt() == null ? null : Timestamp.from(unit.getCreatedAt()));
        values.put(
                "updated_at",
                unit.getUpdatedAt() == null ? null : Timestamp.from(unit.getUpdatedAt()));
        return new Row(values);
    }
}
