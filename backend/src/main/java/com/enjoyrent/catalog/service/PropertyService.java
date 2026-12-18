package com.enjoyrent.catalog.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.cache.PropertyCacheKeys;
import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PublicPropertyContent;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.catalog.cache.PropertyIdBloom;
import com.enjoyrent.catalog.mapper.*;
import com.enjoyrent.catalog.model.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.owner.mapper.OwnerApplicationMapper;
import com.enjoyrent.owner.model.ReviewEvent;
import com.enjoyrent.owner.service.ReviewAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.stream.Collectors;

/** 房源与出租对象业务服务，负责版本化编辑、材料核验、提交审核、管理员决定和上下架。通过主记录行锁及版本号保护并发，修改已审核内容时立即下架并重新审核，公开查询不暴露私有材料。 */
@Service @RequiredArgsConstructor
public class PropertyService {
    /** 通知订阅方重新核对指定房源的公开状态。事件只携带房源编号，避免传播旧内容。 */
    public record PublicStateChanged(long propertyId) {}
    private final ApplicationEventPublisher events;
    private final PropertyMapper properties;
    private final PropertyRevisionMapper revisions;
    private final RentalUnitMapper units;
    private final OwnerApplicationMapper owners;
    private final FileReferenceValidator files;
    private final ReviewAuditService audit;
    private final ObjectMapper json;
    private final BusinessCache cache;

    /** 已认证房东创建草稿，并在同一事务内保存稳定出租对象与首份内容快照。 */
    @Transactional
    public View create(Write input, BusinessActor actor) {
        actor.require("OWNER");
        Long ownerId = owners.verifiedOwner(actor.userId());
        if (ownerId == null) throw fail(HttpStatus.FORBIDDEN, "请先完成房东身份审核");
        validate(input, actor.userId());
        Long housingId = owners.certifiedForListing(actor.userId(), input.ownershipFileId(), input.address().trim());
        if (housingId == null) throw fail(HttpStatus.CONFLICT, "请选择本人已通过认证且尚未创建房源的住房");
        RentalProperty property = new RentalProperty();
        property.setOwnerUserId(actor.userId()); property.setVerifiedOwnerId(ownerId);
        property.setRentalMode(input.rentalMode().name()); property.setStatus("DRAFT");
        property.setAddressKey(addressKey(input));
        property.setPublished(false); property.setVersion(0L); property.setRevisionNumber(1);
        if (properties.lockIdAllocation() == null) throw new IllegalStateException("缺少房源 ID 核对标记行");
        properties.insert(property);
        saveRevision(property, input);
        if (owners.bindListing(housingId, property.getId()) != 1) throw fail(HttpStatus.CONFLICT, "该住房已创建房源，请刷新");
        events.publishEvent(new PropertyIdBloom.Created(property.getId()));
        return managedView(properties.selectById(property.getId()));
    }

    /** 保存新内容版本，审核中禁止编辑；固定产权归属与出租模式，编辑后立即下架并回到草稿。 */
    @Transactional
    public View edit(long id, Edit input, BusinessActor actor) {
        RentalProperty property = ownedLocked(id, actor, input.version());
        if ("PENDING".equals(property.getStatus())) throw fail(HttpStatus.CONFLICT, "房源审核中，暂不能修改");
        if (!property.getRentalMode().equals(input.content().rentalMode().name())) {
            throw fail(HttpStatus.CONFLICT, "本阶段不支持切换出租模式");
        }
        validate(input.content(), actor.userId());
        Write previous=snapshot(property).input();
        if (!previous.address().trim().equals(input.content().address().trim())
                || (!Objects.equals(previous.ownershipFileId(), input.content().ownershipFileId()) && owners.certificationForProperty(id) != null)) {
            throw fail(HttpStatus.CONFLICT, "房源须沿用原产权证明和坐落，另一套住房请另行认证");
        }
        if((!addressKey(previous).equals(addressKey(input.content())) || !sameStructure(previous,input.content())) && properties.protectedUses(id)>0) {
            throw fail(HttpStatus.CONFLICT,"存在有效预约或租赁，请先处理后再调整地址或住房结构");
        }
        property.setAddressKey(addressKey(input.content()));
        property.setRevisionNumber(property.getRevisionNumber()+1); property.setStatus("DRAFT");
        property.setPublished(false); saveRevision(property, input.content()); advance(property);
        return managedView(property);
    }

    /** 提交当前草稿审核，重新校验本人材料与公开图片，拒绝重复提交。 */
    @Transactional
    public View submit(long id, Version input, BusinessActor actor) {
        RentalProperty property = ownedLocked(id, actor, input.version());
        if (!"DRAFT".equals(property.getStatus())) throw fail(HttpStatus.CONFLICT, "请修改并保存草稿后提交审核");
        validate(snapshot(property).input(), actor.userId());
        property.setStatus("PENDING"); property.setPublished(false); advance(property);
        return managedView(property);
    }

    /** 管理员审核待审版本，拒绝自审和陈旧页面，并与审核事件共同提交。 */
    @Transactional
    public View review(long id, Review input, BusinessActor actor) {
        actor.require("ADMIN");
        RentalProperty property = locked(id, input.version());
        if (property.getOwnerUserId() == actor.userId()
                || Objects.equals(property.getVerifiedOwnerId(),owners.verifiedOwner(actor.userId())))
            throw fail(HttpStatus.FORBIDDEN, "不能审核本人房源");
        if (!"PENDING".equals(property.getStatus())) throw fail(HttpStatus.CONFLICT, "房源已审核或尚未提交");
        if (input.approve()) {
            if (!Objects.equals(property.getVerifiedOwnerId(), owners.verifiedOwner(property.getOwnerUserId()))) {
                throw fail(HttpStatus.CONFLICT, "房东认证身份已变化，请人工核查");
            }
            validate(snapshot(property).input(), property.getOwnerUserId());
        }
        property.setStatus(input.approve() ? "APPROVED" : "REJECTED"); property.setPublished(false);
        advance(property);
        audit.record("PROPERTY", id, property.getRevisionNumber(), actor.userId(), property.getStatus(), input.reason().trim());
        return managedView(property);
    }

    /** 房东对已审核版本上下架，上架前再次校验材料；审核通过不会自动上架。 */
    @Transactional
    public View publish(long id, Publication input, BusinessActor actor) {
        RentalProperty property = ownedLocked(id, actor, input.version());
        if (!"APPROVED".equals(property.getStatus())) throw fail(HttpStatus.CONFLICT, "只有审核通过的房源可以上下架");
        if (input.published()) validate(snapshot(property).input(), actor.userId());
        property.setPublished(input.published()); advance(property);
        return managedView(property);
    }

    /** 匿名浏览审核通过且已上架的房源，城市、模式及标题支持有界筛选。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> browse(String city, String mode, String q, int page, int size) {
        PageResult.validate(page, size);
        if (city.length()>50 || q.length()>80 || !Set.of("", "WHOLE", "ROOM").contains(mode)) {
            throw fail(HttpStatus.BAD_REQUEST, "筛选参数不合法");
        }
        return new PageResult<>(publicViews(properties.published(city, mode, q, size, (page-1)*size)),
                page, size, properties.publishedCount(city, mode, q));
    }

    /** 按当前用户读取收藏。整页共用一个回源许可，单条房源详情仍走版本缓存。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> favorites(BusinessActor actor, int page, int size) {
        PageResult.validate(page, size);
        return cache.readPublicPrimary(() -> new PageResult<>(
                publicViews(properties.favorites(actor.userId(), size, (page-1)*size)),
                page, size, properties.favoriteCount(actor.userId())));
    }

    /** 批量转换当页已查出的版本快照，使用与公开详情一致的脱敏规则，无需逐条查询。 */
    private List<View> publicViews(List<PropertyMapper.PublicationSnapshot> rows) {
        return rows.stream().map(row -> PropertyPublicLoader.project(row, json).asView()).toList();
    }

    /** 匿名读取公开房源详情，未上架和未批准的房源统一返回404。 */
    public View publicDetail(long id) {
        return publicContent(id).asView();
    }

    /** 按编号访问当前版本的公开缓存，非法编号、未找到和不可见房源统一按不存在处理。 */
    public PublicPropertyContent publicContent(long id) {
        if (id <= 0) throw missing();
        var content = PublicPropertyContent.class.cast(cache.get(PropertyCacheKeys.publicContent(id)));
        if (content == null) throw missing();
        return content;
    }

    /** 只解析当前公开版本中的单元。分间照片、设施和介绍严格随单元；整租可沿用整套资料。 */
    public PublicUnit publicUnit(long propertyId, long unitId) {
        var property = publicContent(propertyId);
        UnitView unit = property.requireUnit(unitId);
        List<OtherRoom> otherRooms = List.of();
        if (property.rentalMode() == RentalMode.ROOM) {
            otherRooms = property.units().stream().filter(item -> item.id() != unitId).map(item -> {
                var photos = item.details() == null ? null : item.details().photoFileIds();
                return new OtherRoom(item.id(), item.name(), item.area(), item.monthlyRentFen(),
                        photos == null || photos.isEmpty() ? null : photos.getFirst());
            }).toList();
        } else {
            UnitDetails d = unit.details();
            var details = new UnitDetails(d == null ? null : d.orientation(),
                    d == null || d.description() == null || d.description().isBlank() ? property.description() : d.description(),
                    d == null || d.photoFileIds() == null || d.photoFileIds().isEmpty() ? property.photoFileIds() : d.photoFileIds(),
                    d == null ? null : d.toilet(), d == null ? null : d.shower(),
                    d == null ? null : d.wifi(), d == null ? null : d.washer());
            unit = new UnitView(unit.id(), unit.code(), unit.name(), unit.area(), unit.monthlyRentFen(), details);
        }
        return new PublicUnit(propertyId, property.rentalMode(), property.city(), property.district(), property.community(), unit, otherRooms);
    }

    /** 房东只读取本人房源；管理员入口可以读取审核所需的私有字段。 */
    public View detail(long id, BusinessActor actor, boolean admin) {
        return managedView(accessible(id, actor, admin));
    }

    /** 查询本人房源或管理员审核队列，采用固定排序与有界分页。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> managed(BusinessActor actor, boolean admin, String status, int page, int size) {
        PageResult.validate(page, size);
        var query = new LambdaQueryWrapper<RentalProperty>();
        if (admin) {
            actor.require("ADMIN");
            if (!Set.of("DRAFT", "PENDING", "APPROVED", "REJECTED").contains(status)) throw fail(HttpStatus.BAD_REQUEST, "审核状态不合法");
            query.eq(RentalProperty::getStatus, status);
        } else {
            actor.require("OWNER"); query.eq(RentalProperty::getOwnerUserId, actor.userId());
        }
        long count = properties.selectCount(query);
        var rows = properties.selectList(query.orderByDesc(RentalProperty::getId)
                .last("LIMIT " + size + " OFFSET " + ((page-1)*size)));
        if (rows.isEmpty()) return new PageResult<>(List.of(), page, size, count);
        var ids = rows.stream().map(RentalProperty::getId).toList();
        var versions = revisions.currentPage(ids, admin ? actor.userId() : null).stream().collect(
                Collectors.toMap(PropertyRevisionMapper.Current::propertyId, version -> version));
        var histories = audit.pageHistory("PROPERTY", ids);
        var items = rows.stream().map(property -> {
            var current = versions.get(property.getId());
            if (current == null || current.revisionNumber() != property.getRevisionNumber())
                throw new IllegalStateException("房源版本缺失");
            return managedView(property, json.readValue(current.snapshotJson(), Snapshot.class),
                    histories.getOrDefault(property.getId(), List.of()), current.housingApplicationId(),
                    admin ? current.reviewBlocked() : null);
        }).toList();
        return new PageResult<>(items, page, size, count);
    }

    /** 分页读取有权限房源的不可变内容版本，避免历史记录无限增长时全量输出。 */
    public PageResult<RevisionView> history(long id, BusinessActor actor, boolean admin, int page, int size) {
        accessible(id, actor, admin); PageResult.validate(page, size);
        var query = new LambdaQueryWrapper<PropertyRevision>().eq(PropertyRevision::getPropertyId, id);
        long count = revisions.selectCount(query);
        return new PageResult<>(revisions.selectList(query.orderByDesc(PropertyRevision::getRevisionNumber)
                .last("LIMIT " + size + " OFFSET " + ((page-1)*size))).stream()
                .map(r -> new RevisionView(r.getRevisionNumber(), json.readValue(r.getSnapshotJson(), Snapshot.class), r.getCreatedAt())).toList(), page, size, count);
    }

    /** 检查房源归属，其他房东不能通过ID探测私有房源。 */
    private RentalProperty accessible(long id, BusinessActor actor, boolean admin) {
        actor.require(admin ? "ADMIN" : "OWNER");
        RentalProperty property = properties.selectById(id);
        if (property == null || (!admin && property.getOwnerUserId()!=actor.userId())) throw missing();
        return property;
    }

    /** 以固定顺序获取房源锁并检查房东归属与当前认证身份。 */
    private RentalProperty ownedLocked(long id, BusinessActor actor, long version) {
        actor.require("OWNER");
        RentalProperty property = properties.lock(id);
        if (property==null || property.getOwnerUserId()!=actor.userId()) throw missing();
        if (property.getVersion()!=version) throw fail(HttpStatus.CONFLICT, "房源已变化，请刷新后重试");
        if (!Objects.equals(property.getVerifiedOwnerId(), owners.verifiedOwner(actor.userId()))) throw fail(HttpStatus.FORBIDDEN, "认证身份不匹配");
        return property;
    }

    /** 锁内比较客户端版本，陈旧写入统一返回409。 */
    private RentalProperty locked(long id, long version) {
        RentalProperty property = properties.lock(id);
        if (property == null) throw missing();
        if (property.getVersion()!=version) throw fail(HttpStatus.CONFLICT, "房源已变化，请刷新后重试");
        return property;
    }

    /** 在已有主记录锁保护下递增并发版本并更新状态。 */
    private void advance(RentalProperty property) {
        property.setVersion(property.getVersion()+1);
        if (properties.updateById(property)!=1) throw new IllegalStateException("房源状态保存失败");
        events.publishEvent(new PublicStateChanged(property.getId()));
        cache.invalidateAfterCommit(PropertyCacheKeys.publicContent(property.getId()), property.getVersion());
    }

    /** 校验出租对象结构与材料引用，拒绝重复编码、重复图片及模式不一致。 */
    private void validate(Write input, long owner) {
        if (input.units()==null || input.units().isEmpty() || input.units().size()>20
                || input.units().stream().anyMatch(Objects::isNull)
                || input.units().stream().map(UnitInput::code).distinct().count()!=input.units().size()) {
            throw fail(HttpStatus.BAD_REQUEST, "出租对象为空、重复或数量超限");
        }
        if (input.rentalMode()==RentalMode.WHOLE && (input.units().size()!=1 || !"WHOLE".equals(input.units().getFirst().code()))) {
            throw fail(HttpStatus.BAD_REQUEST, "整租须且只能有一个编码为WHOLE的出租对象");
        }
        if (input.rentalMode()==RentalMode.ROOM && input.units().stream().anyMatch(u -> "WHOLE".equals(u.code()))) {
            throw fail(HttpStatus.BAD_REQUEST, "分间不能包含整租对象");
        }
        files.require(input.ownershipFileId(), owner, FilePurpose.PROPERTY_OWNERSHIP);
        if (input.photoFileIds()==null || input.photoFileIds().isEmpty() || input.photoFileIds().size()>10
                || new HashSet<>(input.photoFileIds()).size()!=input.photoFileIds().size()) throw fail(HttpStatus.BAD_REQUEST, "房源图片数量不合法或重复");
        input.photoFileIds().forEach(id -> files.require(id, owner, FilePurpose.PUBLIC_IMAGE));
        for (UnitInput unit : input.units()) {
            var photos = unit.details() == null ? null : unit.details().photoFileIds();
            if (photos == null) continue;
            if (photos.size() > 10 || new HashSet<>(photos).size() != photos.size())
                throw fail(HttpStatus.BAD_REQUEST, "单元照片最多十张且不能重复");
            photos.forEach(id -> files.require(id, owner, FilePurpose.PUBLIC_IMAGE));
        }
    }

    /** 为对象编码复用或分配稳定ID，并新增完整内容快照，不更新既有版本。 */
    private void saveRevision(RentalProperty property, Write input) {
        List<UnitView> views = new ArrayList<>();
        for (UnitInput unit : input.units()) {
            RentalUnit stable = units.selectOne(new LambdaQueryWrapper<RentalUnit>()
                    .eq(RentalUnit::getPropertyId, property.getId()).eq(RentalUnit::getUnitCode, unit.code()));
            if (stable==null) {
                stable = new RentalUnit(); stable.setPropertyId(property.getId()); stable.setUnitCode(unit.code()); units.insert(stable);
            }
            views.add(new UnitView(stable.getId(), unit.code(), unit.name(), unit.area(), unit.monthlyRentFen(), unit.details()));
        }
        PropertyRevision revision = new PropertyRevision(); revision.setPropertyId(property.getId());
        revision.setRevisionNumber(property.getRevisionNumber()); revision.setSnapshotJson(json.writeValueAsString(new Snapshot(input, views)));
        if (revisions.insert(revision)!=1) throw new IllegalStateException("房源版本保存失败");
    }

    /** 读取主记录所指向的当前完整快照，缺失时视为内部一致性错误。 */
    private Snapshot snapshot(RentalProperty property) {
        PropertyRevision revision = revisions.selectOne(new LambdaQueryWrapper<PropertyRevision>()
                .eq(PropertyRevision::getPropertyId, property.getId()).eq(PropertyRevision::getRevisionNumber, property.getRevisionNumber()));
        if (revision==null) throw new IllegalStateException("房源版本缺失");
        return json.readValue(revision.getSnapshotJson(), Snapshot.class);
    }

    /** 比较稳定房间编码、名称与面积，租金或文字说明变化不视为拆改住房结构。 */
    private boolean sameStructure(Write left,Write right){
        return left.units().stream().map(u->u.code()+"|"+u.name()+"|"+u.area().stripTrailingZeros()).sorted().toList()
                .equals(right.units().stream().map(u->u.code()+"|"+u.name()+"|"+u.area().stripTrailingZeros()).sorted().toList());
    }

    /** 规范化位置字段并生成同产权人内唯一的住房标识，避免同套住房重复创建整租与分间房源。 */
    private String addressKey(Write input) {
        String text = java.text.Normalizer.normalize(String.join("|", input.city(), input.district(), input.community(), input.address()),
                java.text.Normalizer.Form.NFKC).replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    /** 仅管理场景组装原始地址、产权材料和审核事件，公开投影不依赖此方法。 */
    private View managedView(RentalProperty property) {
        return managedView(property, snapshot(property), audit.history("PROPERTY", property.getId()),
                owners.certificationForProperty(property.getId()), null);
    }

    /** 合并私有版本和产权，非管理队列省略审核人相关信息。 */
    private View managedView(RentalProperty property, Snapshot snapshot, List<ReviewEvent> history, Long housingId,
                             Boolean reviewBlocked) {
        Write data = snapshot.input();
        return new View(property.getId(), property.getVersion(), property.getRevisionNumber(), data.rentalMode(),
                property.getStatus(), Boolean.TRUE.equals(property.getPublished()), data.title(), data.city(), data.district(), data.community(),
                data.address(), data.description(), data.ownershipFileId(), data.photoFileIds(), snapshot.units(),
                history, property.getUpdatedAt(), data.province()==null?"":data.province(), housingId, reviewBlocked);
    }

    /** 对不存在或无权读取的房源返回相同提示。 */
    private ResponseStatusException missing() { return fail(HttpStatus.NOT_FOUND, "房源不存在或不可访问"); }

    /** 创建固定业务提示的HTTP异常。 */
    private ResponseStatusException fail(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
