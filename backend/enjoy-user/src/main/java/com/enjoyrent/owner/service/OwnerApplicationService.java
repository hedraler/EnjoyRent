package com.enjoyrent.owner.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.owner.dto.OwnerContracts.*;
import com.enjoyrent.owner.mapper.*;
import com.enjoyrent.owner.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** 房东身份及产权分别审核。对同一申请人的写操作先锁账号，只有同组两项审核通过才关联账号并授权。 */
@Service @RequiredArgsConstructor
public class OwnerApplicationService {
    private final OwnerApplicationMapper applications;
    private final HousingApplicationMapper housing;
    private final VerifiedOwnerMapper identities;
    private final FileReferenceValidator files;
    private final ReviewAuditService audit;
    private final OwnerIdentityHasher hasher;
    private final ObjectMapper json;
    private final com.enjoyrent.identity.service.PublicProfiles profiles;

    /** 首次申请原子保存两份待审材料；迁移前未配对的待审记录可由本人补齐。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View submit(Submit input, BusinessActor actor) {
        long user = actor.userId();
        lockUser(user);
        String name = input.legalName().trim();
        HousingApplication existing = housing.submitted(user, input.requestId().toString());
        if (existing != null) {
            if (existing.getIdentityApplicationId() == null) throw keyConflict();
            OwnerApplication identity = applications.selectById(existing.getIdentityApplicationId());
            if (!sameApplicant(identity, existing)) throw keyConflict();
            if (!name.equals(identity.getLegalName()) || !ids(identity.getIdentityFileIdsJson()).equals(input.identityFileIds())
                    || !matches(existing, input.housing())) throw keyConflict();
            return view(identity);
        }
        if (applications.verifiedOwner(user) != null) throw fail(HttpStatus.CONFLICT, "你已完成身份认证，可直接申请新增住房");
        OwnerApplication identity = applications.unfinished(user);
        if (identity != null && housing.firstHousing(identity.getId()) != null)
            throw fail(HttpStatus.CONFLICT, "已有一组认证申请正在审核");
        checkFiles(input.identityFileIds(), user, FilePurpose.OWNER_IDENTITY, 2, 2);
        checkNewHousing(input.housing(), user);
        if (identity == null) identity = new OwnerApplication();
        identity.setApplicantUserId(user);
        identity.setLegalName(name);
        identity.setIdentityFileIdsJson(json.writeValueAsString(input.identityFileIds()));
        identity.setStatus("PENDING");
        if (identity.getId() == null) applications.insert(identity);
        else applications.updateById(identity);
        insertHousing(user, identity.getId(), name, input.housing(), input.requestId());
        return view(applications.selectById(identity.getId()));
    }

    /** 已认证房东复用已核实姓名，只提交新住房的产权材料。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HousingView addHousing(AddHousing input, BusinessActor actor) {
        actor.require("OWNER");
        long user = actor.userId();
        lockUser(user);
        String name = housing.verifiedName(user);
        if (name == null) throw fail(HttpStatus.FORBIDDEN, "请先完成房东认证");
        HousingApplication existing = housing.submitted(user, input.requestId().toString());
        if (existing != null) {
            if (existing.getIdentityApplicationId() != null || !matches(existing, input.housing())) throw keyConflict();
            return housingView(existing);
        }
        checkNewHousing(input.housing(), user);
        return housingView(insertHousing(user, null, name, input.housing(), input.requestId()));
    }

    /** 核验待审产权图片、来源与同一住房的重复申请。 */
    private void checkNewHousing(HousingMaterials input, long user) {
        checkFiles(input.certificateFileIds(), user, FilePurpose.PROPERTY_OWNERSHIP, 1, 10);
        if (housing.openCertificate(user, input.certificateNumber().trim(), input.propertyLocation().trim()) > 0)
            throw fail(HttpStatus.CONFLICT, "此住房已有产权认证记录，请查看申请记录");
    }

    /** 在调用方的事务中新增产权申请，首套必带对应身份申请编号。 */
    private HousingApplication insertHousing(long user, Long identityId, String name, HousingMaterials input, UUID key) {
        HousingApplication row = new HousingApplication();
        row.setApplicantUserId(user);
        row.setIdentityApplicationId(identityId);
        row.setRequestId(key.toString());
        row.setLegalName(name);
        row.setCertificateFileIdsJson(json.writeValueAsString(input.certificateFileIds()));
        row.setCertificateNumber(input.certificateNumber().trim());
        row.setPropertyLocation(input.propertyLocation().trim());
        row.setStatus("PENDING");
        housing.insert(row);
        return housing.selectById(row.getId());
    }

    /** 按材料顺序和证载文字判断一次请求的重试内容是否一致。 */
    private boolean matches(HousingApplication row, HousingMaterials input) {
        return ids(row.getCertificateFileIdsJson()).equals(input.certificateFileIds())
                && row.getCertificateNumber().equals(input.certificateNumber().trim())
                && row.getPropertyLocation().equals(input.propertyLocation().trim());
    }

    /** 查询本人的身份及关联首套申请。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> mine(BusinessActor actor, int page, int size) {
        return identityPage(new LambdaQueryWrapper<OwnerApplication>().eq(OwnerApplication::getApplicantUserId, actor.userId()), page, size);
    }

    /** 管理员按状态分页读取身份申请。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> queue(BusinessActor actor, String status, int page, int size) {
        actor.require("ADMIN");
        checkStatus(status);
        return identityPage(new LambdaQueryWrapper<OwnerApplication>().eq(OwnerApplication::getStatus, status), page, size);
    }

    /** 管理员按状态分页读取产权认证队列。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<HousingView> housingQueue(BusinessActor actor, String status, int page, int size) {
        actor.require("ADMIN");
        checkStatus(status);
        PageResult.validate(page, size);
        long total = housing.selectCount(new LambdaQueryWrapper<HousingApplication>().eq(HousingApplication::getStatus, status));
        var rows = housing.reviewPage(actor.userId(), status, size, (page - 1) * size);
        return new PageResult<>(rows.stream().map(this::housingView).toList(), page, size, total);
    }

    /** 房东查询自己的产权记录，可只筛选未绑定出租房源且已通过的有效认证。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<HousingView> myHousing(BusinessActor actor, boolean available, int page, int size) {
        actor.require("OWNER");
        var query = new LambdaQueryWrapper<HousingApplication>().eq(HousingApplication::getApplicantUserId, actor.userId());
        if (available) query.eq(HousingApplication::getStatus, "APPROVED").isNull(HousingApplication::getRentalPropertyId)
                .and(q -> q.isNull(HousingApplication::getIdentityApplicationId).or().inSql(HousingApplication::getIdentityApplicationId,
                        "SELECT id FROM owner_application WHERE status='APPROVED' AND applicant_user_id=owner_housing_application.applicant_user_id"));
        return housingPage(query, page, size);
    }

    /** 核实身份并记录决定和历史；仅当本组产权也已通过时授权。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View review(long id, Review input, BusinessActor actor) {
        actor.require("ADMIN");
        OwnerApplication initial = applications.selectById(id);
        if (initial == null) throw fail(HttpStatus.NOT_FOUND, "身份申请不存在");
        lockForReview(initial.getApplicantUserId(), actor);
        OwnerApplication identity = applications.lock(id);
        requirePending(identity.getStatus());
        HousingApplication first = housing.firstHousing(id);
        if (input.approve()) {
            if (!sameApplicant(identity, first)) throw fail(HttpStatus.CONFLICT, "请等待申请人补齐本人首套住房认证材料");
            checkFiles(ids(identity.getIdentityFileIdsJson()), identity.getApplicantUserId(), FilePurpose.OWNER_IDENTITY, 2, 2);
            String hash = hasher.hash(input.identityNumber());
            identities.ensure(hash, identity.getLegalName());
            VerifiedOwner owner = identities.byHash(hash);
            requireIndependentReviewer(owner.getId(),actor);
            if (!owner.getLegalName().equals(identity.getLegalName())) throw fail(HttpStatus.CONFLICT, "已核实身份的姓名不一致，请人工核查");
            identity.setVerifiedOwnerId(owner.getId());
        }
        identity.setStatus(input.approve() ? "APPROVED" : "REJECTED");
        identity.setReviewerUserId(actor.userId());
        identity.setReviewReason(input.reason().trim());
        identity.setReviewedAt(Instant.now());
        applications.updateById(identity);
        audit.record("OWNER", id, 1, actor.userId(), identity.getStatus(), identity.getReviewReason());
        grantIfComplete(identity, first);
        return view(identity);
    }

    /** 记录独立的产权审核决定；首套按明确关联查找身份，后续住房不变更角色。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HousingView reviewHousing(long id, HousingReview input, BusinessActor actor) {
        actor.require("ADMIN");
        HousingApplication initial = housing.selectById(id);
        if (initial == null) throw fail(HttpStatus.NOT_FOUND, "产权申请不存在");
        lockForReview(initial.getApplicantUserId(), actor);
        HousingApplication row = housing.lock(id);
        requirePending(row.getStatus());
        OwnerApplication identity = row.getIdentityApplicationId()==null ? null : applications.selectById(row.getIdentityApplicationId());
        if (input.approve() && row.getIdentityApplicationId()!=null && !sameApplicant(identity, row))
            throw fail(HttpStatus.CONFLICT,"身份与住房申请人不一致，请核对关联材料");
        Long ownerId = identity == null ? applications.verifiedOwner(row.getApplicantUserId()) : identity.getVerifiedOwnerId();
        if (ownerId != null) {
            identities.lockById(ownerId);
        }
        requireIndependentReviewer(ownerId, actor);
        if (input.approve())
            checkFiles(ids(row.getCertificateFileIdsJson()), row.getApplicantUserId(), FilePurpose.PROPERTY_OWNERSHIP, 1, 10);
        row.setStatus(input.approve() ? "APPROVED" : "REJECTED");
        row.setReviewerUserId(actor.userId());
        row.setReviewReason(input.reason().trim());
        row.setReviewedAt(Instant.now());
        housing.updateById(row);
        if (identity != null) grantIfComplete(identity, row);
        return housingView(row);
    }

    /** 同一自然人的多个账号可以分别申请，但已核实为同一产权人的账号必须回避。 */
    private void requireIndependentReviewer(Long verifiedOwnerId, BusinessActor actor) {
        if (verifiedOwnerId != null && verifiedOwnerId.equals(applications.verifiedOwner(actor.userId()))) {
            throw fail(HttpStatus.FORBIDDEN, "不能审核本人名下的认证申请");
        }
    }

    /** 身份可能在产权审核后才明确。授权前核对同组两项审核人的最新归属，冲突时回滚本次决定。 */
    private void grantIfComplete(OwnerApplication identity, HousingApplication first) {
        if (!sameApplicant(identity, first)
                || !"APPROVED".equals(identity.getStatus()) || !"APPROVED".equals(first.getStatus())) {
            return;
        }
        if (identity.getApplicantUserId().equals(identity.getReviewerUserId())
                || identity.getApplicantUserId().equals(first.getReviewerUserId())
                || applications.relatedReviewers(identity.getVerifiedOwnerId(),
                        identity.getReviewerUserId(), first.getReviewerUserId()) > 0) {
            throw fail(HttpStatus.CONFLICT, "前一项审核人与申请人为同一产权人，请驳回本项并由无关联的管理员审核新申请");
        }
        applications.link(identity.getApplicantUserId(), identity.getVerifiedOwnerId());
        applications.grantOwner(identity.getApplicantUserId());
        profiles.changed(identity.getApplicantUserId());
    }

    /** 确认身份与产权材料属于同一组申请和同一账号。 */
    private boolean sameApplicant(OwnerApplication identity, HousingApplication first) {
        return identity != null && first != null && identity.getId().equals(first.getIdentityApplicationId())
                && identity.getApplicantUserId().equals(first.getApplicantUserId());
    }

    /** 所有申请写入共用账号锁，以相同顺序串行化重试和审核。 */
    private void lockUser(long user) {
        if (applications.lockUser(user) == null) throw fail(HttpStatus.CONFLICT, "申请人账号不可用");
    }

    /** 禁止自审，并与同账号其他创建与审核操作串行。 */
    private void lockForReview(long user, BusinessActor actor) {
        if (user == actor.userId()) throw fail(HttpStatus.FORBIDDEN, "不能审核本人申请");
        lockUser(user);
    }

    /** 已决定的申请不能重复审核。 */
    private void requirePending(String status) {
        if (!"PENDING".equals(status)) throw fail(HttpStatus.CONFLICT, "申请已审核，请刷新");
    }

    /** 验证文件数量、去重、用途、就绪状态、归属与可见性。 */
    private void checkFiles(List<Long> ids, long user, FilePurpose purpose, int min, int max) {
        if (ids == null || ids.size() < min || ids.size() > max || ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size())
            throw fail(HttpStatus.BAD_REQUEST, "材料数量不合法或图片重复");
        ids.forEach(id -> files.require(id, user, purpose));
    }

    /** 仅支持持久化的三种审核状态。 */
    private void checkStatus(String status) {
        if (!Set.of("PENDING", "APPROVED", "REJECTED").contains(status)) throw fail(HttpStatus.BAD_REQUEST, "审核状态不合法");
    }

    /** 分页并转换身份申请。 */
    private PageResult<View> identityPage(LambdaQueryWrapper<OwnerApplication> query, int page, int size) {
        PageResult.validate(page, size);
        long total = applications.selectCount(query);
        var rows = applications.selectList(query.orderByDesc(OwnerApplication::getId).last("LIMIT " + size + " OFFSET " + ((page-1)*size)));
        if (rows.isEmpty()) return new PageResult<>(List.of(), page, size, total);
        var ids = rows.stream().map(OwnerApplication::getId).toList();
        var first = housing.selectList(new LambdaQueryWrapper<HousingApplication>()
                        .in(HousingApplication::getIdentityApplicationId, ids)).stream()
                .collect(Collectors.toMap(HousingApplication::getIdentityApplicationId, row -> row));
        var history = audit.pageHistory("OWNER", ids);
        var items = rows.stream().map(row -> view(row, first.get(row.getId()),
                history.getOrDefault(row.getId(), List.of()))).toList();
        return new PageResult<>(items, page, size, total);
    }

    /** 分页并转换产权申请。 */
    private PageResult<HousingView> housingPage(LambdaQueryWrapper<HousingApplication> query, int page, int size) {
        PageResult.validate(page, size);
        long total = housing.selectCount(query);
        var rows = housing.selectList(query.orderByDesc(HousingApplication::getId).last("LIMIT " + size + " OFFSET " + ((page-1)*size)));
        return new PageResult<>(rows.stream().map(this::housingView).toList(), page, size, total);
    }

    /** 仅供本人或审核人员的身份和首套材料视图。 */
    private View view(OwnerApplication row) {
        return view(row, housing.firstHousing(row.getId()), audit.history("OWNER", row.getId()));
    }

    /** 合并身份和本人首套材料，保留原有身份审核历史。 */
    private View view(OwnerApplication row, HousingApplication first, List<ReviewEvent> history) {
        return new View(row.getId(), row.getApplicantUserId(), row.getLegalName(), ids(row.getIdentityFileIdsJson()),
                row.getStatus(), row.getReviewReason(), row.getVerifiedOwnerId(), row.getCreatedAt(), row.getReviewedAt(),
                history, sameApplicant(row, first) ? housingView(first) : null);
    }

    /** 转换私有证载信息及其审核结果。 */
    private HousingView housingView(HousingApplication row) {
        return new HousingView(row.getId(), row.getApplicantUserId(), row.getIdentityApplicationId(), row.getLegalName(),
                ids(row.getCertificateFileIdsJson()), row.getCertificateNumber(), row.getPropertyLocation(), row.getStatus(),
                row.getReviewReason(), row.getCreatedAt(), row.getReviewedAt(), row.getRentalPropertyId(), row.getReviewBlocked());
    }

    /** 恢复以提交顺序保存的文件引用。 */
    private List<Long> ids(String raw) { return Arrays.asList(json.readValue(raw, Long[].class)); }

    /** 请求标识已用于不同类型或内容的申请。 */
    private ResponseStatusException keyConflict() { return fail(HttpStatus.CONFLICT, "此次提交标识已用于另一份材料"); }

    /** 返回对应业务错误与HTTP状态。 */
    private ResponseStatusException fail(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
