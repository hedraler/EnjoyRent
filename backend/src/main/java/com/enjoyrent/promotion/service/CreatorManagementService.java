package com.enjoyrent.promotion.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.*;
import com.enjoyrent.promotion.mapper.CreatorManagementMapper;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.CreatorManagementRecord;
import com.enjoyrent.promotion.model.PromotionCardRecord.Card;
import com.enjoyrent.promotion.model.RentalUnitContext;
import com.enjoyrent.promotion.model.UnitUnavailableReason;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;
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

    /** 分页整理创作者自己的帖子和互动数据，并按实际展示的图片及合作信息标注来源。 */
    public ContentPage content(
            BusinessActor actor, String kind, String status, String keyword, int days, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(kind, "all", "normal", "promotion");
        oneOf(status, "all", "PUBLIC", "HIDDEN");
        if (!Set.of(0, 7, 30, 90).contains(days)) {
            throw bad("时间范围不合法");
        }
        var counts = counts(mapper.contentCounts(actor.userId(), kind, keyword.trim(), days));
        var rows = mapper.content(actor.userId(), kind, status, keyword.trim(), days, size, (page - 1) * size);
        posts.loadCards(rows);
        var items = rows.stream().map(row -> {
            var post = posts.ownDetail(row, actor);
            String source = post.photoFileIds().isEmpty() ? "TEXT" : row.getPhotoCount() > 0 ? "POST" : "PROPERTY";
            var card = row.getCard();
            return new ManagedContent(post, row.getLikeCount(), row.getFavoriteCount(), row.getCommentCount(), source,
                    card == null ? null : property(card),
                    card == null ? null : card.authorizationStatus());
        }).toList();
        return new ContentPage(counts, new PageResult<>(items, page, size, total(counts, status)));
    }

    /** 查询本人合作，分别计算已结束与临近到期数量，并按最新授权及出租状态判断能否继续发帖。 */
    public CooperationPage cooperations(BusinessActor actor, String status, String keyword, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(status, "all", "PENDING", "ACTIVE", "ended", "expiring");
        var counts = counts(mapper.cooperationCounts(actor.userId(), keyword.trim()));
        counts.put("ended", counts.get("all") - counts.getOrDefault("PENDING", 0L) - counts.getOrDefault("ACTIVE", 0L));
        long expiring = mapper.expiringCount(actor.userId(), keyword.trim());
        var rows = mapper.cooperations(actor.userId(), status, keyword.trim(), size, (page - 1) * size);
        var cards = context.cards(rows.stream().map(CooperationRecord::getId).toList());
        var items = rows.stream()
                .map(record -> managedCooperation(actor, record, cards.get(record.getId())))
                .toList();
        return new CooperationPage(counts, expiring, new PageResult<>(items, page, size,
                status.equals("expiring") ? expiring : total(counts, status)));
    }

    /** 按原单元定位本人的现有报价。仅在需要新申请时才要求房源仍可推广。 */
    public UnitEntry entry(BusinessActor actor, long unitId) {
        actor.require("CREATOR");
        if (unitId <= 0) {
            throw bad("出租对象编号不合法");
        }
        var record = mapper.currentCooperation(actor.userId(), unitId);
        ManagedCooperation current = null;
        PropertySummary summary;
        if (record == null) {
            summary = unit(actor, unitId);
        } else {
            var card = context.cards(List.of(record.getId())).get(record.getId());
            current = managedCooperation(actor, record, card);
            summary = current.property();
        }
        return new UnitEntry(summary.propertyId(), unitId, current,
                mapper.previouslyCooperated(actor.userId(), unitId));
    }

    /** 校验合作和房源卡片都属于当前创作者，列表和直接进入时遵守相同的可见性限制。 */
    private ManagedCooperation managedCooperation(BusinessActor actor, CooperationRecord record, Card card) {
        if (card == null || record.getCreatorUserId() != actor.userId()
                || card.unit().getCreatorUserId() != actor.userId()
                || !Objects.equals(record.getUnitId(), card.unit().getUnitId())) {
            throw missing();
        }
        return new ManagedCooperation(cooperations.view(record), property(card), card.publishable());
    }

    /** 按类型、状态和关键词查询本人奖励。状态计数随类型与关键词变化，账户收益汇总保留全部范围。 */
    public RewardPage rewards(BusinessActor actor, String kind, String status, String keyword, int page, int size) {
        validate(actor, page, size, keyword);
        oneOf(kind, "all", "ARRIVAL_REWARD", "DEAL_REWARD");
        oneOf(status, "all", "WAITING", "SETTLED", "DISPUTED", "REVERSED", "REJECTED");
        var counts = counts(mapper.rewardCounts(actor.userId(), kind, keyword.trim()));
        var items = mapper.rewards(actor.userId(), kind, status, keyword.trim(), size, (page - 1) * size).stream().map(this::rewardView).toList();
        return new RewardPage(mapper.rewardSummary(actor.userId()), counts, new PageResult<>(items, page, size, total(counts, status)));
    }

    /** 查看本人单笔奖励，记录不存在或属于其他创作者时统一按未找到处理。 */
    public ManagedReward reward(BusinessActor actor, long id) {
        actor.require("CREATOR");
        var row = mapper.reward(actor.userId(), id);
        if (row == null) {
            throw missing();
        }
        return rewardView(row);
    }

    /** 申请合作前核对公开出租对象，不返回门牌地址、产权凭证或审核中快照。 */
    public PropertySummary unit(BusinessActor actor, long unitId) {
        actor.require("CREATOR");
        var unit = context.findUnit(unitId);
        if (unit == null) {
            throw missing();
        }
        context.available(unit);
        if (context.self(unit, actor.userId())) {
            throw bad("不能申请推广本人或同一产权人的房源");
        }
        return listedProperty(unit, null, json.readTree(unit.getSnapshotJson()), mapper.username(unit.getOwnerUserId()));
    }

    /** 复用已读取的单元上下文。已出租的房源可保留展示资料，其他不可用情形仅返回占位信息。 */
    private PropertySummary property(Card card) {
        var unit = card.unit();
        long unitId = unit.getUnitId();
        var reason = card.reason();
        if (reason != null && reason != UnitUnavailableReason.RENTED) {
            return new PropertySummary(null, unitId, "房源暂不可用", "出租对象 #" + unitId,
                    "", "", null, null, null, "", false, reason);
        }
        return listedProperty(unit, reason, card.snapshot(), unit.getOwnerUsername());
    }

    /** 从房源快照中提取对应单元名称、面积、租金及房源封面，并附房东账号名和可用状态。 */
    private PropertySummary listedProperty(
            RentalUnitContext unit, UnitUnavailableReason reason, JsonNode snapshot, String ownerName) {
        long unitId = unit.getUnitId();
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
                ownerName, reason == null, reason);
    }

    /** 映射本人的奖励金额、冲正信息与本次异议版本。 */
    private ManagedReward rewardView(CreatorManagementRecord.Reward row) {
        return new ManagedReward(row.getId(), row.getBookingId(), row.getIntentId(), row.getKind(), row.getGrossFen(),
                row.getFeeFen(), row.getNetFen(), row.getStatus(), row.getEligibleAt(), row.getSettledAt(), row.getReversedAt(),
                row.getReason(), row.getReversalReason(), row.getPropertyTitle(), row.getPropertyId(), row.getUnitId(),
                row.getVersion());
    }
    /** 校验创作者身份、分页范围和搜索词长度。 */
    private void validate(BusinessActor actor, int page, int size, String keyword) {
        actor.require("CREATOR");
        PageResult.validate(page, size);
        if (keyword == null || keyword.length() > 100) {
            throw bad("搜索词最多100字");
        }
    }
    /** 将各列表的类型和状态限制在该查询允许的取值内。 */
    private void oneOf(String value, String... allowed) {
        if (!Arrays.asList(allowed).contains(value)) {
            throw bad("筛选条件不合法");
        }
    }
    /** 将分组统计转换为页面所需的状态映射，另行计算跨状态总数。 */
    private Map<String, Long> counts(List<CreatorManagementRecord.Count> rows) {
        Map<String, Long> counts = new LinkedHashMap<>();
        rows.forEach(row -> counts.put(row.getStatus(), row.getCount()));
        counts.put("all", rows.stream().mapToLong(CreatorManagementRecord.Count::getCount).sum());
        return counts;
    }
    /** 获取选中状态的分页总数，查询未返回该组时按零处理。 */
    private long total(Map<String, Long> counts, String status) {
        return counts.getOrDefault(status, 0L);
    }
}
