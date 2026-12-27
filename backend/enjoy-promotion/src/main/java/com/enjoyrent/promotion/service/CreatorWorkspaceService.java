package com.enjoyrent.promotion.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorWorkspaceContracts.*;
import com.enjoyrent.promotion.mapper.CreatorWorkspaceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;
import static com.enjoyrent.common.business.BusinessRules.bad;

/** 创作者工作台概览编排，复用正式帖子详情和图片兜底规则，不变更合作或资金状态。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CreatorWorkspaceService {
    private final CreatorWorkspaceMapper mapper;
    private final CommunityPostService posts;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean projected;

    /** 验证创作者角色并查询本人概览，管理员身份也不能扩大到其他账号。 */
    public Overview overview(BusinessActor actor, String kind, int page, int size) {
        actor.require("CREATOR");
        PageResult.validate(page, size);
        if (!Set.of("all", "normal", "promotion").contains(kind)) {
            throw bad("内容类型不合法");
        }
        var row = mapper.stats(actor.userId(),projected);
        var stats = new Stats(
                row.getPublishedCount(), row.getNormalCount(), row.getPromotionCount(),
                row.getActiveCooperations(), row.getExpiringCooperations(), row.getPendingOffers(),
                row.getSettledNetFen());
        var rows = mapper.posts(actor.userId(), kind, size, (page - 1) * size);
        posts.loadCards(rows);
        var content = rows.stream()
                .map(item -> new Content(posts.publicDetail(item), item.getLikeCount(),
                        item.getFavoriteCount(), item.getCommentCount()))
                .toList();
        long total = switch (kind) {
            case "normal" -> stats.normalCount();
            case "promotion" -> stats.promotionCount();
            default -> stats.publishedCount();
        };
        return new Overview(stats, new PageResult<>(content, page, size, total));
    }
}
