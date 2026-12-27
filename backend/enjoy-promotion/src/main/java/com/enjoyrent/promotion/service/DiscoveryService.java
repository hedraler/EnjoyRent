package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.dto.PromotionContracts.UnitPostSummary;
import com.enjoyrent.promotion.mapper.DiscoveryMapper;
import com.enjoyrent.promotion.ranking.HomeRankQuery;

import org.springframework.beans.factory.annotation.Value;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/** 发现页查询与本人浏览历史服务，负责筛选校验及帖子与阅读状态组合。房源阅读、帖子阅读和推广归因分别保存。 */
@Service
@RequiredArgsConstructor
public class DiscoveryService {

    private final DiscoveryMapper mapper;
    private final CommunityPostService posts;
    private final com.enjoyrent.promotion.Listings listings;
    private final com.enjoyrent.infrastructure.shard.UserShards shards;
    private final com.enjoyrent.common.business.BusinessStore db;
    private final tools.jackson.databind.ObjectMapper json;
    private final HomeRankQuery homePosts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.promotion.ranking.HomeFeed homeFeed;

    /** 组合公开首页及本人阅读历史，匿名不读取账号关系。 */
    @Transactional
    public PageResult<Post> home(String keyword, int page, int size, BusinessActor viewer) {
        PageResult.validate(page, size);

        long user = viewer == null ? 0 : viewer.userId();
        int offset = (page - 1) * size;
        if(!keyword.isBlank())throw bad("有词搜索必须通过搜索服务");
        var asOf=java.time.LocalDateTime.ofInstant(java.time.Instant.now(),java.time.ZoneOffset.UTC);
            if (homeFeed != null) return homeFeed.browse(page, size, viewer, asOf);
            var ids = homePosts.byId(offset, size, asOf);
            return new PageResult<>(homePosts.cards(ids, user, asOf), page, size, homePosts.count(asOf));
    }

    /** 验证房源和单元仍公开，再读取关联帖子的摘要和总数。 */
    public PageResult<UnitPostSummary> unitPosts(long propertyId, long unitId, int page, int size) {
        PageResult.validate(page, size);
        var property=listings.home(propertyId);
        var snapshot=json.readTree(property.snapshot());
        if(java.util.stream.StreamSupport.stream(snapshot.path("units").spliterator(),false)
                .noneMatch(x->x.path("id").asLong()==unitId))throw missing();
        var photo=snapshot.path("input").path("photoFileIds").path(0);
        Long cover=photo.isNumber()?photo.asLong():null;
        return new PageResult<>(mapper.unitPosts(unitId, cover, size, (page - 1) * size),
                page, size, mapper.unitPostCount(unitId));
    }

    /** 确认帖子公开可读后幂等保存本人阅读，绝不产生推广来源。 */
    @Transactional
    public void viewPost(long id, BusinessActor actor) {
        posts.detail(id);
        view(actor.userId(),id,false);
    }

    /** 确认房源公开可读后保存本人阅读，与关联推广帖共享房源已读状态。 */
    @Transactional
    public void viewProperty(long id, BusinessActor actor) {
        listings.home(id);
        view(actor.userId(),id,true);
    }
    private void view(long user,long id,boolean home) {
        var table=home?com.enjoyrent.infrastructure.shard.UserShards.Table.user_property_view
                :com.enjoyrent.infrastructure.shard.UserShards.Table.user_post_view;
        db.update("INSERT INTO "+shards.table(table,user)+"(user_id,"+(home?"property_id":"post_id")
                 +(db.postgres()
                ? ") VALUES(?,?) ON CONFLICT(user_id,"+(home?"property_id":"post_id")+") DO UPDATE SET viewed_at=statement_timestamp()"
                : ") VALUES(?,?) ON DUPLICATE KEY UPDATE viewed_at=CURRENT_TIMESTAMP(3)"),user,id);
    }
}
