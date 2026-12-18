package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.model.CommunityPostRecord;
import com.enjoyrent.promotion.model.PostPageRecord;
import com.enjoyrent.promotion.model.PostRegionRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import org.springframework.beans.factory.annotation.Autowired;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 社区内容业务服务，负责帖子发布、隐藏和公开展示。协调图片引用、普通帖地区及动态合作卡片，保留历史内容与权限边界。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CommunityPostService {

    private final CommunityPostMapper mapper;
    private final CooperationService cooperations;
    private final PromotionContextService context;
    private final PromotionEventService events;
    private final FileReferenceValidator files;
    private final ObjectMapper json;
    @Autowired(required = false) private PostRankEvents rank;

    /** 创作者中心只允许发布关联本人有效授权的推广帖，图片可以留空。 */
    public Post publishPromotion(PostInput input, BusinessActor actor) {
        actor.require("CREATOR");
        if (input.cooperationId() == null) {
            throw bad("请选择已授权的推广房源");
        }
        return publish(input, actor);
    }

    /** 发布普通图文或带有效本人合作的推广帖，图片只能引用本人公开文件。 */
    public Post publish(PostInput input, BusinessActor actor) {
        if (input.cooperationId() != null) {
            var cooperation = cooperations.require(input.cooperationId());
            var unit = context.lockUnit(cooperation.getUnitId());
            cooperation = cooperations.require(input.cooperationId());
            actor.require("CREATOR");
            if (cooperation.getCreatorUserId() != actor.userId()) {
                throw missing();
            }
            if (!context.valid(cooperation, unit)) {
                throw conflict("合作或出租对象不可推广");
            }
        }
        if (input.cooperationId() == null
                && (region(input.province()).isEmpty()
                        || region(input.city()).isEmpty()
                        || region(input.district()).isEmpty())) {
            throw bad("请填写帖子所在的省、市、区县");
        }
        for (Long fileId : input.photoFileIds()) {
            files.require(fileId, actor.userId(), FilePurpose.PUBLIC_IMAGE);
        }
        CommunityPostRecord record = new CommunityPostRecord();
        record.setAuthorUserId(actor.userId());
        record.setTitle(input.title().trim());
        record.setBody(input.body().trim());
        record.setPhotoIdsJson(json.writeValueAsString(input.photoFileIds()));
        record.setCooperationId(input.cooperationId());
        mapper.insert(record);
        if (input.cooperationId() == null) {
            mapper.insertRegion(
                    record.getId(),
                    region(input.province()),
                    region(input.city()),
                    region(input.district()));
        }
        events.event(actor, "POST", record.getId(), "PUBLISH", "发布内容");
        if (rank != null) rank.created(record.getId());
        return read(record.getId(), false);
    }

    /** 作者或管理员隐藏帖子，先锁房源再锁帖子，历史来源不删除。 */
    public void hide(long id, Hide input, BusinessActor actor) {
        CommunityPostRecord initial = mapper.find(id);
        if (initial == null) {
            throw missing();
        }
        if (initial.getCooperationId() != null) {
            context.lockUnit(cooperations.require(initial.getCooperationId()).getUnitId());
        }
        CommunityPostRecord record = mapper.lock(id);
        if (record.getAuthorUserId() != actor.userId() && !actor.roles().contains("ROLE_ADMIN")) {
            throw missing();
        }
        if (record.getStatus().equals("HIDDEN")) {
            return;
        }
        if (record.getVersion() != input.version()) {
            throw conflict("帖子版本已变化");
        }
        mapper.hide(id);
        if (rank != null) rank.changed(id);
        events.event(actor, "POST", id, "HIDE", input.reason());
    }

    /** 按标题及正文分页浏览公开帖子，不输出私有住房地址。 */
    @Transactional(readOnly = true)
    public PageResult<Post> browse(String keyword, int page, int size) {
        PageResult.validate(page, size);
        if (keyword.length() > 100) {
            throw bad("搜索词过长");
        }
        var rows = mapper.browse(keyword, size, (page - 1) * size);
        return new PageResult<>(publicDetails(rows), page, size, mapper.browseCount(keyword));
    }

    /** 社区浏览和作者主页按分页顺序组装公开内容，同页合作卡片只读取一次。 */
    @Transactional(readOnly = true)
    List<Post> publicDetails(List<PostPageRecord> rows) {
        loadCards(rows);
        return rows.stream().map(this::publicDetail).toList();
    }

    /** 读取公开帖子详情，隐藏内容不通过公开入口返回。 */
    @Transactional(readOnly = true)
    public Post detail(long id) {
        return read(id, true);
    }

    /** 工作台读取本人单篇内容，允许下架历史但不扩大公开详情访问权限。 */
    @Transactional(readOnly = true)
    public Post ownDetail(long id, BusinessActor actor) {
        CommunityPostRecord record = mapper.find(id);
        if (record == null || record.getAuthorUserId() != actor.userId()) {
            throw missing();
        }
        return read(record);
    }

    /** 收藏列表只展示本人收藏且仍然公开的帖子，单独统计全部匹配记录。 */
    @Transactional(readOnly = true)
    public PageResult<Post> favorites(BusinessActor actor, int page, int size) {
        PageResult.validate(page, size);
        var rows = mapper.favorites(actor.userId(), size, (page - 1) * size);
        loadCards(rows);
        var items = rows.stream().map(this::publicDetail).toList();
        return new PageResult<>(items, page, size, mapper.favoriteCount(actor.userId()));
    }

    /** 批量装载当前页所需的合作卡片，复核帖子与授权的作者一致，保持原分页顺序。 */
    @Transactional(readOnly = true)
    void loadCards(List<? extends PostPageRecord> rows) {
        var ids = rows.stream().map(CommunityPostRecord::getCooperationId)
                .filter(Objects::nonNull).distinct().toList();
        var cards = context.cards(ids);
        for (var row : rows) {
            if (row.getCooperationId() != null) {
                var card = cards.get(row.getCooperationId());
                if (card == null || card.unit().getCreatorUserId() != row.getAuthorUserId()) {
                    throw missing();
                }
                row.setCard(card);
            }
        }
    }

    /** 从管理页已加载的数据读取本人帖子，包括主动隐藏的历史内容。 */
    Post ownDetail(PostPageRecord row, BusinessActor actor) {
        if (row.getAuthorUserId() != actor.userId()) {
            throw missing();
        }
        return pageDetail(row);
    }

    /** 公开概览和收藏入口均要求当前帖子公开，不通过批量路径绕过隐藏状态。 */
    Post publicDetail(PostPageRecord row) {
        if (!"PUBLIC".equals(row.getStatus())) {
            throw missing();
        }
        return pageDetail(row);
    }

    /** 使用列表已经加载的地区、房源及可用性结果组装详情，不再逐项查询。 */
    private Post pageDetail(PostPageRecord row) {
        if (row.getCooperationId() == null) {
            return view(row, row.region(), null, null, null, false);
        }
        var card = row.getCard();
        return view(row, null, card.unit().getUnitId(), card.unit(), card.snapshot(), card.publishable());
    }

    /** 分页读取本人全部帖子，包括已隐藏记录。 */
    @Transactional(readOnly = true)
    public PageResult<Post> myPosts(BusinessActor actor, int page, int size) {
        PageResult.validate(page, size);
        var rows = mapper.byAuthor(actor.userId(), false, size, (page - 1) * size);
        loadCards(rows);
        var items = rows.stream().map(row -> ownDetail(row, actor)).toList();
        return new PageResult<>(items, page, size, mapper.authorCount(actor.userId(), false));
    }

    /** 组装帖子和卡片，按合作单元从当前版本读取出租信息。 */
    private Post read(long id, boolean publicOnly) {
        CommunityPostRecord record = mapper.find(id);
        if (record == null || (publicOnly && !record.getStatus().equals("PUBLIC"))) {
            throw missing();
        }
        return read(record);
    }

    /** 单篇详情使用已有的实时授权和房源校验，普通帖子单独加载地区。 */
    private Post read(CommunityPostRecord record) {
        if (record.getCooperationId() == null) {
            return view(record, mapper.region(record.getId()), null, null, null, false);
        }
        var cooperation = cooperations.require(record.getCooperationId());
        var unit = context.findUnit(cooperation.getUnitId());
        boolean active = unit != null && context.valid(cooperation, unit);
        var snapshot = unit == null ? null : json.readTree(unit.getSnapshotJson());
        return view(record, null, cooperation.getUnitId(), unit, snapshot, active);
    }

    /** 单篇和列表使用相同的公开字段、当前单元和图片回退规则。 */
    private Post view(
            CommunityPostRecord record,
            PostRegionRecord region,
            Long unitId,
            RentalUnitContext unit,
            JsonNode snapshot,
            boolean active) {
        Long cooperationId = record.getCooperationId();
        Long propertyId = null;
        Long rent = null;
        String province = region == null ? "" : region.getProvince();
        String city = region == null ? "" : region.getCity();
        String district = region == null ? "" : region.getDistrict();
        String mode = "";
        String community = "";
        String unitName = "";
        BigDecimal unitArea = null;
        JsonNode publicInput = null;
        if (snapshot != null) {
            propertyId = unit.getId();
            var location = snapshot.path("input");
            province = location.path("province").asText("");
            city = location.path("city").asText("");
            district = location.path("district").asText("");
            mode = unit.getRentalMode();
            if ("APPROVED".equals(unit.getStatus()) && Boolean.TRUE.equals(unit.getPublished())) {
                publicInput = location;
                community = location.path("community").asText("");
            }
            for (var item : snapshot.path("units")) {
                if (item.path("id").asLong() == unitId) {
                    if (item.hasNonNull("monthlyRentFen")) {
                        rent = item.path("monthlyRentFen").asLong();
                    }
                    if (publicInput != null) {
                        unitName = item.path("name").asText("");
                        var area = item.path("area");
                        unitArea = area.isNumber() ? area.decimalValue() : null;
                    }
                    break;
                }
            }
        }
        return new Post(
                record.getId(),
                record.getAuthorUserId(),
                record.getTitle(),
                record.getBody(),
                resolveDisplayPhotoFileIds(record.getPhotoIdsJson(), publicInput),
                cooperationId,
                unitId,
                propertyId,
                active,
                record.getStatus(),
                record.getVersion(),
                record.getCreatedAt(),
                province,
                city,
                district,
                mode,
                community,
                unitName,
                unitArea,
                rent,
                false,
                false,
                record.getAuthorUsername());
    }

    /**
     * 统一确定展示图片：优先使用帖子原图，其次使用关联房源当前公开版本的照片，均无图则返回空列表呈现文字帖。
     * 不合并两组图片、不回写原帖，也不借用待审核或已下架房源的照片。
     */
    private List<Long> resolveDisplayPhotoFileIds(String postPhotosJson, JsonNode publicInput) {
        List<Long> photos = new ArrayList<>();
        for (var item : json.readTree(postPhotosJson)) {
            photos.add(item.asLong());
        }
        if (!photos.isEmpty()) {
            return photos;
        }
        if (publicInput != null) {
            var propertyPhotos = publicInput.path("photoFileIds");
            if (propertyPhotos.isArray()) {
                for (var item : propertyPhotos) {
                    photos.add(item.asLong());
                }
            }
        }
        return photos;
    }

    /** 规范可选地区字段并限制直接服务调用的长度。 */
    private String region(String value) {
        String text = value == null ? "" : value.trim();
        if (text.length() > 50) {
            throw bad("地区名称过长");
        }
        return text;
    }
}
