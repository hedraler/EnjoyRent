package com.enjoyrent.booking.creator;

import com.enjoyrent.booking.creator.CreatorRewards.*;
import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController @RequestMapping("/api/creator")
@RequiredArgsConstructor
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class CreatorRewardController {
    private final CreatorRewardMapper mapper;
    /** 按当前创作者身份查询收益明细与净收益汇总。 */
    @GetMapping("/rewards")
    public ApiResponse<RewardPage> rewards(Authentication auth,
            @RequestParam(defaultValue = "all") String kind, @RequestParam(defaultValue = "all") String status,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "8") int size) {
        return ApiResponse.success(rewards(BusinessActor.from(auth), kind, status, keyword, page, size));
    }

    /** 只允许创作者查看归属于本人账号的奖励。 */
    @GetMapping("/rewards/{id}")
    public ApiResponse<ManagedReward> reward(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(reward(BusinessActor.from(auth), id));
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
