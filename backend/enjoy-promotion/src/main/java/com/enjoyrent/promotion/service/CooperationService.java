package com.enjoyrent.promotion.service;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.mapper.CooperationMapper;
import com.enjoyrent.promotion.model.CooperationRecord;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

/** 创作者合作业务服务，负责报价幂等、房东决定和合作撤销。所有合作变更在房源锁保护下检查归属及版本。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CooperationService {
    private final com.enjoyrent.promotion.Listings listings;

    public static final String RULES = "2026-11-independent";

    private final CooperationMapper mapper;
    private final PromotionContextService context;
    private final PromotionEventService events;
    @Autowired(required=false)
    private PostRankEvents rank;

    /** 为当前可出租对象提交报价，同UUID同内容返回原记录。 */
    public Cooperation offer(Offer input, BusinessActor actor) {
        Instant expiry = input.expiresAt().truncatedTo(ChronoUnit.MILLIS);
        actor.require("CREATOR");
        if (input.arrivalFen() < 0
                || input.dealFen() < 0
                || input.arrivalFen() + input.dealFen() <= 0
                || input.arrivalFen() > 100000000
                || input.dealFen() > 100000000) {
            throw bad("请填写有效独立奖励");
        }
        var existing = mapper.request(actor.userId(), input.requestId().toString());
        if (existing != null) return replay(input, expiry, existing);
        listings.requireUnit(input.unitId());
        var unit = context.lockUnit(input.unitId());
        CooperationRecord prior = mapper.lockRequest(actor.userId(), input.requestId().toString());
        if (prior != null) return replay(input, expiry, prior);
        context.available(unit);
        if (context.self(unit, actor.userId())) {
            throw forbidden();
        }
        Instant now = Instant.now();
        if (!expiry.isAfter(now) || expiry.isAfter(now.plus(Duration.ofDays(366)))) {
            throw bad("授权到期时间须在未来一年内");
        }
        var expiredCooperations = rank == null ? List.<Long>of()
                : mapper.expiredActive(input.unitId(), actor.userId(), now);
        mapper.expire(input.unitId(), actor.userId(), now);
        if (rank != null) expiredCooperations.forEach(rank::cooperationChanged);
        if (mapper.activeCount(input.unitId(), actor.userId()) > 0) {
            throw conflict("请先处理已有合作，改价需重新申请");
        }
        CooperationRecord record = new CooperationRecord();
        record.setUnitId(input.unitId());
        record.setOwnerUserId(unit.getOwnerUserId());
        record.setCreatorUserId(actor.userId());
        record.setArrivalFen(input.arrivalFen());
        record.setDealFen(input.dealFen());
        record.setRulesVersion(RULES);
        record.setExpiresAt(expiry);
        record.setRequestId(input.requestId().toString());
        mapper.insert(record);
        events.event(actor, "COOPERATION", record.getId(), "OFFER", "提交独立到场与成交报价");
        return view(require(record.getId()));
    }

    private Cooperation replay(Offer input, Instant expiry, CooperationRecord prior) {
        if (prior.getUnitId() != input.unitId() || prior.getArrivalFen() != input.arrivalFen()
                || prior.getDealFen() != input.dealFen() || !prior.getExpiresAt().equals(expiry)) {
            throw conflict("请求标识已用于不同报价");
        }
        return view(prior);
    }

    /** 接受报价前复核创作者账号、产权关系和有效期。房东仍可拒绝已停用账号的待处理报价。 */
    public Cooperation decide(long id, Decision input, BusinessActor actor) {
        actor.require("OWNER");
        CooperationRecord found = require(id);
        if(input.approve())listings.requireUnit(found.getUnitId());
        var unit = context.lockUnit(found.getUnitId());
        CooperationRecord record = require(id);
        if (record.getOwnerUserId() != actor.userId()) {
            throw missing();
        }
        if (record.getVersion() != input.version() || !record.getStatus().equals("PENDING")) {
            throw conflict("合作状态已变化");
        }
        if (input.approve()) {
            context.available(unit);
            if (mapper.lockEnabledCreator(record.getCreatorUserId()) == null) {
                throw conflict("创作者账号已停用，暂不能接受合作");
            }
            if (context.self(unit, record.getCreatorUserId())
                    || expired(record.getExpiresAt(), Instant.now())) {
                throw conflict("合作已失效或属于自我推广");
            }
        }
        String status = input.approve() ? "ACTIVE" : "REJECTED";
        Instant acceptedAt = input.approve() ? Instant.now() : null;
        mapper.decide(id, status, input.reason().trim(), acceptedAt);
        events.event(
                actor, "COOPERATION", id, input.approve() ? "ACCEPT" : "REJECT", input.reason());
        return view(require(id));
    }

    /** 合作双方撤销待处理或有效授权，重复撤销返回原状态。 */
    public Cooperation revoke(long id, Hide input, BusinessActor actor) {
        CooperationRecord initial = require(id);
        context.lockUnit(initial.getUnitId());
        CooperationRecord record = require(id);
        if (record.getOwnerUserId() != actor.userId()
                && record.getCreatorUserId() != actor.userId()) {
            throw missing();
        }
        if (record.getStatus().equals("REVOKED")) {
            return view(record);
        }
        if (record.getVersion() != input.version()
                || !Set.of("PENDING", "ACTIVE").contains(record.getStatus())) {
            throw conflict("合作状态已变化");
        }
        mapper.revoke(id, input.reason().trim());
        if (rank != null && "ACTIVE".equals(record.getStatus())) rank.cooperationChanged(id);
        events.event(actor, "COOPERATION", id, "REVOKE", input.reason());
        return view(require(id));
    }

    /** 分页读取本人参与的全部合作。 */
    @Transactional(readOnly = true)
    public PageResult<Cooperation> mine(BusinessActor actor, int page, int size) {
        return personal(actor, "", page, size);
    }

    /** 按房东或创作者视角读取本人合作，禁止任意字段筛选。 */
    @Transactional(readOnly = true)
    public PageResult<Cooperation> personalCooperations(
            BusinessActor actor, String perspective, int page, int size) {
        PageResult.validate(page, size);
        switch (perspective) {
            case "owner" -> actor.require("OWNER");
            case "creator" -> actor.require("CREATOR");
            default -> throw bad("合作视角不合法");
        }
        return personal(actor, perspective, page, size);
    }

    /** 供房东工作台读取本人出租对象的报价，保留原费率和实时有效状态。 */
    @Transactional(readOnly = true)
    public Cooperation ownerQuote(long id, BusinessActor actor) {
        actor.require("OWNER");
        CooperationRecord record = require(id);
        if (record.getOwnerUserId() != actor.userId()) {
            throw missing();
        }
        return view(record);
    }

    /** 按编号读取合作持久化记录，供已校验作用域的业务流程使用。 */
    @Transactional(readOnly = true)
    public CooperationRecord require(long id) {
        CooperationRecord record = mapper.find(id);
        if (record == null) {
            throw missing();
        }
        return record;
    }

    /** 组合统一分页条件及展示数据。 */
    private PageResult<Cooperation> personal(
            BusinessActor actor, String perspective, int page, int size) {
        PageResult.validate(page, size);
        var items =
                mapper.personal(actor.userId(), perspective, size, (page - 1) * size).stream()
                        .map(this::view)
                        .toList();
        return new PageResult<>(
                items, page, size, mapper.personalCount(actor.userId(), perspective));
    }

    /** 按原报价计算两种奖励的独立费用，过期只调整展示状态。 */
    @Transactional(readOnly=true)
    public java.util.Map<Long,Cooperation> ownerQuotes(BusinessActor actor,java.util.List<Long> ids) {
        actor.require("OWNER");
        if(ids.isEmpty())return java.util.Map.of();
        return mapper.ownerQuotes(actor.userId(),ids).stream().map(this::view)
                .collect(java.util.stream.Collectors.toMap(Cooperation::id,java.util.function.Function.identity()));
    }

    Cooperation view(CooperationRecord record) {
        return display(record);
    }

    /** 复用同一份费用与展示状态计算。调用者已按当前用户限定报价的可见范围。 */
    public static Cooperation display(CooperationRecord record) {
        long arrival = record.getArrivalFen();
        long deal = record.getDealFen();
        String status = PromotionContextService.authorizationStatus(record.getStatus(), record.getExpiresAt());
        return new Cooperation(
                record.getId(),
                record.getUnitId(),
                record.getOwnerUserId(),
                record.getCreatorUserId(),
                arrival,
                fee(arrival),
                arrival - fee(arrival),
                deal,
                fee(deal),
                deal - fee(deal),
                6,
                record.getRulesVersion(),
                record.getExpiresAt(),
                status,
                record.getVersion(),
                record.getReason());
    }
}
