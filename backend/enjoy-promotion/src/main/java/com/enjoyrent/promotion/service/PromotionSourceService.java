package com.enjoyrent.promotion.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.Attribution.Source;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.mapper.PromotionSourceMapper;
import com.enjoyrent.promotion.model.RentalUnitContext;
import java.util.UUID;

import static com.enjoyrent.common.business.BusinessRules.conflict;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 推广来源业务服务，负责有效访问记录、预约最近来源选择及接受前重检。归因与普通阅读历史分开，来源受益人只从合作记录确定。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PromotionSourceService {

    private final PromotionSourceMapper mapper;
    private final CommunityPostMapper postMapper;
    private final CommunityPostService posts;
    private final CooperationService cooperations;
    private final PromotionContextService context;

    /** 回执丢失时复用已提交点击，不更新触达时间，也不能让同一编号改绑其他帖子。 */
    private boolean replay(long tenantId, long postId, String clickId) {
        if (clickId == null) {
            return false;
        }
        Long recorded = mapper.recordedPost(tenantId, clickId);
        if (recorded != null && recorded != postId) {
            throw conflict("点击编号与帖子不一致，请重新打开房源");
        }
        return recorded != null;
    }

    /** 登录用户打开有效房源卡时保存来源，在房源锁内再次判重，自我推广及失效卡片不写入。 */
    public boolean touch(long postId, BusinessActor actor, UUID click) {
        String clickId = click == null ? null : click.toString();
        if (replay(actor.userId(), postId, clickId)) {
            return true;
        }
        // 老客户端继续使用详情接口的 404 语义，带编号的请求可明确收到未归因回执。
        Long cooperationId = click == null ? posts.detail(postId).cooperationId() : posts.publicCooperation(postId);
        if (cooperationId == null) {
            return false;
        }
        var cooperation = cooperations.require(cooperationId);
        var unit = context.lockUnit(cooperation.getUnitId());
        if (replay(actor.userId(), postId, clickId)) {
            return true;
        }
        cooperation = cooperations.require(cooperationId);
        if (!context.valid(cooperation, unit)
                || context.self(unit, actor.userId())
                || cooperation.getCreatorUserId() == actor.userId()) {
            return false;
        }
        if (postMapper.publicId(postId) == null) {
            return false;
        }
        mapper.insert(actor.userId(), postId, cooperation.getId(), cooperation.getUnitId(), clickId);
        return true;
    }

    /** 在已有预约事务及房源锁下选择最近六十天最后有效来源。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Source source(long unitId, long tenantId) {
        var record = mapper.latest(unitId, tenantId);
        if (record == null) {
            return null;
        }
        return new Source(
                record.getTouchId(),
                record.getPostId(),
                record.getCooperationId(),
                record.getCreatorUserId(),
                record.getArrivalFen(),
                record.getDealFen(),
                6,
                record.getRulesVersion());
    }

    /** 重检原合作与帖子，不将原来源切换为后续点击产生的新来源。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean stillValid(Source source, RentalUnitContext unit) {
        if (source == null) {
            return true;
        }
        var cooperation = cooperations.require(source.cooperationId());
        return context.valid(cooperation, unit) && postMapper.publicId(source.postId()) != null;
    }
}
