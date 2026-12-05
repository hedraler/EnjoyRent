package com.enjoyrent.promotion.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Source;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.mapper.PromotionSourceMapper;
import com.enjoyrent.promotion.model.RentalUnitContext;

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

    /** 登录用户打开有效房源卡时保存来源，自我推广及失效卡片不写入。 */
    public boolean touch(long postId, BusinessActor actor) {
        var post = posts.detail(postId);
        if (post.cooperationId() == null) {
            return false;
        }
        var cooperation = cooperations.require(post.cooperationId());
        var unit = context.lockUnit(cooperation.getUnitId());
        cooperation = cooperations.require(post.cooperationId());
        if (!context.valid(cooperation, unit)
                || context.self(unit, actor.userId())
                || cooperation.getCreatorUserId() == actor.userId()) {
            return false;
        }
        if (postMapper.publicId(postId) == null) {
            return false;
        }
        mapper.insert(actor.userId(), postId, cooperation.getId(), cooperation.getUnitId());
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
