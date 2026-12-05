package com.enjoyrent.promotion.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.*;
import com.enjoyrent.promotion.mapper.CreatorManagementMapper;
import com.enjoyrent.promotion.model.CreatorManagementRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import com.enjoyrent.promotion.model.UnitUnavailableReason;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 管理页面的本人只读快照，沿用合作有效性和帖子图片解析规则，不执行结算或记账。 */
@Service @RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CreatorManagementService {
    private final CreatorManagementMapper mapper;
    private final CommunityPostService posts;
    private final CooperationService cooperations;
    private final PromotionContextService context;
    private final ObjectMapper json;

    public ContentPage content(BusinessActor actor, String kind, String status, String keyword, int days, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(kind, "all", "normal", "promotion");
        oneOf(status, "all", "PUBLIC", "HIDDEN");
        if (!Set.of(0, 7, 30, 90).contains(days)) throw bad("时间范围不合法");
        var counts = counts(mapper.contentCounts(actor.userId(), kind, keyword.trim(), days));
        var items = mapper.content(actor.userId(), kind, status, keyword.trim(), days, size, (page - 1) * size).stream().map(row -> {
            var post = posts.ownDetail(row.getId(), actor);
            String source = post.photoFileIds().isEmpty() ? "TEXT" : row.getPhotoCount() > 0 ? "POST" : "PROPERTY";
            var cooperation = post.cooperationId() == null ? null : cooperations.require(post.cooperationId());
            return new ManagedContent(post, row.getLikeCount(), row.getFavoriteCount(), row.getCommentCount(), source,
                    cooperation == null ? null : property(cooperation.getUnitId()),
                    cooperation == null ? null : cooperations.view(cooperation).status());
        }).toList();
        return new ContentPage(counts, new PageResult<>(items, page, size, total(counts, status)));
    }

    public CooperationPage cooperations(BusinessActor actor, String status, String keyword, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(status, "all", "PENDING", "ACTIVE", "ended", "expiring");
        var counts = counts(mapper.cooperationCounts(actor.userId(), keyword.trim()));
        counts.put("ended", counts.get("all") - counts.getOrDefault("PENDING", 0L) - counts.getOrDefault("ACTIVE", 0L));
        long expiring = mapper.expiringCount(actor.userId(), keyword.trim());
        var items = mapper.cooperations(actor.userId(), status, keyword.trim(), size, (page - 1) * size).stream().map(id -> {
            var record = cooperations.require(id);
            var unit = context.findUnit(record.getUnitId());
            return new ManagedCooperation(cooperations.view(record), property(record.getUnitId(), unit),
                    unit != null && context.valid(record, unit));
        }).toList();
        return new CooperationPage(counts, expiring, new PageResult<>(items, page, size,
                status.equals("expiring") ? expiring : total(counts, status)));
    }

    public RewardPage rewards(BusinessActor actor, String kind, String status, String keyword, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(kind, "all", "ARRIVAL_REWARD", "DEAL_REWARD");
        oneOf(status, "all", "WAITING", "SETTLED", "DISPUTED", "REVERSED", "REJECTED");
        var counts = counts(mapper.rewardCounts(actor.userId(), kind, keyword.trim()));
        var items = mapper.rewards(actor.userId(), kind, status, keyword.trim(), size, (page - 1) * size).stream().map(this::rewardView).toList();
        return new RewardPage(mapper.rewardSummary(actor.userId()), counts, new PageResult<>(items, page, size, total(counts, status)));
    }

    public ManagedReward reward(BusinessActor actor, long id) {
        actor.require("CREATOR");
        var row = mapper.reward(actor.userId(), id);
        if (row == null) throw missing();
        return rewardView(row);
    }

    /** 申请合作前核对公开出租对象，不返回门牌地址、产权凭证或审核中快照。 */
    public PropertySummary unit(BusinessActor actor, long unitId) {
        actor.require("CREATOR");
        var unit = context.findUnit(unitId);
        if (unit == null) throw missing();
        context.available(unit);
        if (context.self(unit, actor.userId())) throw bad("不能申请推广本人或同一产权人的房源");
        return listedProperty(unit, null);
    }

    private PropertySummary property(long unitId) {
        return property(unitId, context.findUnit(unitId));
    }

    private PropertySummary property(long unitId, RentalUnitContext unit) {
        var reason = context.unavailableReason(unit);
        if (reason != null && reason != UnitUnavailableReason.RENTED) {
            return new PropertySummary(null, unitId, "房源暂不可用", "出租对象 #" + unitId,
                    "", "", null, null, null, "", false, reason);
        }
        return listedProperty(unit, reason);
    }

    private PropertySummary listedProperty(RentalUnitContext unit, UnitUnavailableReason reason) {
        long unitId = unit.getUnitId();
        var snapshot = json.readTree(unit.getSnapshotJson());
        var input = snapshot.path("input");
        String name = "出租对象 #" + unitId;
        Double area = null;
        Long rent = null;
        for (var item : snapshot.path("units")) {
            if (item.path("id").asLong() == unitId) {
                name = item.path("name").asText(name);
                area = item.has("area") ? item.path("area").asDouble() : null;
                rent = item.has("monthlyRentFen") ? item.path("monthlyRentFen").asLong() : null;
            }
        }
        Long photo = input.path("photoFileIds").isEmpty() ? null : input.path("photoFileIds").get(0).asLong();
        return new PropertySummary(unit.getId(), unitId, input.path("title").asText("房源"), name,
                input.path("district").asText(""), unit.getRentalMode(), area, rent, photo,
                mapper.username(unit.getOwnerUserId()), reason == null, reason);
    }

    private ManagedReward rewardView(CreatorManagementRecord.Reward row) {
        return new ManagedReward(row.getId(), row.getBookingId(), row.getIntentId(), row.getKind(), row.getGrossFen(),
                row.getFeeFen(), row.getNetFen(), row.getStatus(), row.getEligibleAt(), row.getSettledAt(), row.getReversedAt(),
                row.getReason(), row.getReversalReason(), row.getPropertyTitle(), row.getPropertyId(), row.getUnitId());
    }
    private void validate(BusinessActor actor, int page, int size, String keyword) {
        actor.require("CREATOR");
        PageResult.validate(page, size);
        if (keyword == null || keyword.length() > 100) throw bad("搜索词最多100字");
    }
    private void oneOf(String value, String... allowed) {
        if (!Arrays.asList(allowed).contains(value)) throw bad("筛选条件不合法");
    }
    private Map<String, Long> counts(List<CreatorManagementRecord.Count> rows) {
        Map<String, Long> counts = new LinkedHashMap<>();
        rows.forEach(row -> counts.put(row.getStatus(), row.getCount()));
        counts.put("all", rows.stream().mapToLong(CreatorManagementRecord.Count::getCount).sum());
        return counts;
    }
    private long total(Map<String, Long> counts, String status) { return counts.getOrDefault(status, 0L); }
}
