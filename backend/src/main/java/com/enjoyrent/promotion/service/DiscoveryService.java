package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.bad;

import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.mapper.DiscoveryMapper;
import com.enjoyrent.promotion.model.DiscoveryFilter;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/** 发现页查询与本人浏览历史服务，负责筛选校验及帖子与阅读状态组合。房源阅读、帖子阅读和推广归因分别保存。 */
@Service
@RequiredArgsConstructor
public class DiscoveryService {

    private final DiscoveryMapper mapper;
    private final CommunityPostService posts;
    private final PropertyService properties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.promotion.ranking.HomeFeed homeFeed;

    /** 组合公开首页及本人阅读历史，匿名不读取账号关系。 */
    @Transactional(readOnly = true)
    public PageResult<Post> home(String keyword, int page, int size, BusinessActor viewer) {
        if (homeFeed!=null && keyword.isBlank()) return homeFeed.browse(page,size,viewer);
        var data = posts.browse(keyword, page, size);
        var items = data.items().stream().map(post -> views(post, viewer)).toList();
        return new PageResult<>(items, page, size, data.total());
    }

    /** 校验地区、出租模式和租金条件，交由Mapper在分页前筛选当前有效推广帖。 */
    @Transactional(readOnly = true)
    public PageResult<Post> find(
            String province,
            String city,
            String district,
            String keyword,
            String mode,
            Long minRent,
            Long maxRent,
            int page,
            int size,
            BusinessActor viewer) {
        PageResult.validate(page, size);
        if (province.length() > 50
                || city.length() > 50
                || district.length() > 50
                || keyword.length() > 100
                || !Set.of("", "WHOLE", "ROOM").contains(mode)) {
            throw bad("筛选条件不合法");
        }
        if ((minRent != null && (minRent < 0 || minRent > 100000000))
                || (maxRent != null && (maxRent < 0 || maxRent > 100000000))
                || (minRent != null && maxRent != null && minRent > maxRent)) {
            throw bad("租金范围不合法");
        }
        // 仅移除城市末尾的“市”，兼容历史“杭州”和定位“杭州市”。
        DiscoveryFilter filter =
                new DiscoveryFilter(
                        normalized(province),
                        normalized(city).replaceFirst("市$", ""),
                        normalized(district),
                        normalized(keyword),
                        mode,
                        minRent,
                        maxRent,
                        !province.isBlank(),
                        !city.isBlank(),
                        !district.isBlank(),
                        !keyword.isBlank());
        long total = mapper.count(filter);
        var items =
                mapper.find(filter, size, (page - 1) * size).stream()
                        .map(id -> views(posts.detail(id), viewer))
                        .toList();
        return new PageResult<>(items, page, size, total);
    }

    /** 确认帖子公开可读后幂等保存本人阅读，绝不产生推广来源。 */
    @Transactional
    public void viewPost(long id, BusinessActor actor) {
        posts.detail(id);
        mapper.viewPost(actor.userId(), id);
    }

    /** 确认房源公开可读后保存本人阅读，与关联推广帖共享房源已读状态。 */
    @Transactional
    public void viewProperty(long id, BusinessActor actor) {
        properties.publicDetail(id);
        mapper.viewProperty(actor.userId(), id);
    }

    /** 读取服务器认证身份对应的两种独立阅读状态。 */
    private Post views(Post post, BusinessActor viewer) {
        if (viewer == null) {
            return post;
        }
        boolean postViewed = mapper.postViews(viewer.userId(), post.id()) > 0;
        boolean propertyViewed =
                post.propertyId() != null
                        && mapper.propertyViews(viewer.userId(), post.propertyId()) > 0;
        return post.withViews(postViewed, propertyViewed);
    }

    /** 将空白筛选规范为空字符串，其余条件保持原有首尾空格处理。 */
    private String normalized(String value) {
        if (value.isBlank()) {
            return "";
        }
        return value.trim();
    }
}
