package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.bad;

import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.dto.PromotionContracts.UnitPostSummary;
import com.enjoyrent.promotion.mapper.DiscoveryMapper;
import com.enjoyrent.promotion.model.DiscoveryFilter;
import com.enjoyrent.promotion.mapper.HomePostSearchMapper;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.promotion.ranking.HomeSearchTerms;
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
    private final PropertyService properties;
    private final HomePostSearchMapper search;
    private final HomeRankQuery homePosts;
    @Value("${app.home-search.fulltext-enabled:true}")
    private boolean fulltextEnabled;
    @Value("${app.home-search.optimized-enabled:true}")
    private boolean optimizedSearch;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.promotion.ranking.HomeFeed homeFeed;

    /** 组合公开首页及本人阅读历史，匿名不读取账号关系。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Post> home(String keyword, int page, int size, BusinessActor viewer) {
        PageResult.validate(page, size);
        var terms = HomeSearchTerms.parse(keyword);
        long user = viewer == null ? 0 : viewer.userId();
        int offset = (page - 1) * size;
        // IDs, count and cards must agree even if a cooperation expires during this request.
        var asOf = search.databaseTime();
        if (terms.terms().isEmpty()) {
            if (homeFeed != null) return homeFeed.browse(page, size, viewer, asOf);
            var ids = homePosts.byId(offset, size, asOf);
            return new PageResult<>(homePosts.cards(ids, user, asOf), page, size, homePosts.count(asOf));
        }
        if (fulltextEnabled && optimizedSearch) {
            return searchPage(terms, asOf, user, page, size, offset);
        }
        var ids = search.find(terms, fulltextEnabled, asOf, size, offset);
        return new PageResult<>(homePosts.cards(ids, user, asOf), page, size, search.count(terms, fulltextEnabled, asOf));
    }

    /** 单词查询与纯单字组合一次扫描取得总数。其他查询优先从末页推导精确总数。 */
    private PageResult<Post> searchPage(HomeSearchTerms terms, LocalDateTime asOf, long user,
                                        int page, int size, int offset) {
        List<Long> ids;
        long total;
        if (terms.terms().size() == 1 || terms.longTerms().isEmpty()) {
            var rows = search.countedPage(terms, asOf, size, offset);
            ids = rows.stream().map(HomePostSearchMapper.CountedId::id).toList();
            total = !rows.isEmpty() ? rows.getFirst().total()
                    : offset == 0 ? 0 : search.exactCount(terms, asOf);
        } else {
            // The extra id distinguishes a full last page from a page with a successor.
            var found = search.pageIds(terms, asOf, size + 1, offset);
            boolean knownEnd = found.size() <= size && (offset == 0 || !found.isEmpty());
            total = knownEnd ? (long) offset + found.size() : search.exactCount(terms, asOf);
            ids = found.subList(0, Math.min(size, found.size()));
        }
        return new PageResult<>(homePosts.cards(ids, user, asOf), page, size, total);
    }

    /** 兼容默认最新排序的内部调用。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Post> find(String province, String city, String district, String keyword, String mode,
                                 Long minRent, Long maxRent, int page, int size, BusinessActor viewer) {
        return find(province, city, district, keyword, mode, minRent, maxRent, "latest", page, size, viewer);
    }

    /** 在同一数据库快照中先按实际出租单元筛选和排序，再批量读取本页卡片与阅读状态。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Post> find(
            String province,
            String city,
            String district,
            String keyword,
            String mode,
            Long minRent,
            Long maxRent,
            String sort,
            int page,
            int size,
            BusinessActor viewer) {
        PageResult.validate(page, size);
        if (province.length() > 50
                || city.length() > 50
                || district.length() > 50
                || keyword.length() > 100
                || !Set.of("latest", "rentAsc", "rentDesc").contains(sort)
                || !Set.of("", "WHOLE", "ROOM").contains(mode)) {
            throw bad("筛选条件不合法");
        }
        if ((minRent != null && (minRent < 0 || minRent > 100000000))
                || (maxRent != null && (maxRent < 0 || maxRent > 100000000))
                || (minRent != null && maxRent != null && minRent > maxRent)) {
            throw bad("租金范围不合法");
        }
        var asOf = search.databaseTime();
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
                        sort,
                        asOf,
                        !province.isBlank(),
                        !city.isBlank(),
                        !district.isBlank(),
                        !keyword.isBlank());
        int offset = (page - 1) * size;
        var ids = mapper.find(filter, size + 1, offset);
        boolean lastPage = ids.size() <= size && (offset == 0 || !ids.isEmpty());
        long total = lastPage ? (long) offset + ids.size() : mapper.count(filter);
        var items = homePosts.cards(ids.subList(0, Math.min(size, ids.size())),
                viewer == null ? 0 : viewer.userId(), asOf);
        return new PageResult<>(items, page, size, total);
    }

    /** 验证房源和单元仍公开，再读取关联帖子的摘要和总数。 */
    public PageResult<UnitPostSummary> unitPosts(long propertyId, long unitId, int page, int size) {
        PageResult.validate(page, size);
        var property = properties.publicContent(propertyId);
        property.requireUnit(unitId);
        Long cover = property.photoFileIds().isEmpty() ? null : property.photoFileIds().getFirst();
        return new PageResult<>(mapper.unitPosts(unitId, cover, size, (page - 1) * size),
                page, size, mapper.unitPostCount(unitId));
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

    /** 将空白筛选规范为空字符串，其余条件保持原有首尾空格处理。 */
    private String normalized(String value) {
        if (value.isBlank()) {
            return "";
        }
        return value.trim();
    }
}
