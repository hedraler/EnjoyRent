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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;

/** 房东认证业务服务，负责材料检查、申请提交和管理员审核。审核通过时在同一事务内建立稳定身份、关联账号、授予OWNER并记录历史，防止重复审核或部分成功。 */
@Service @RequiredArgsConstructor
public class OwnerApplicationService {
    private final OwnerApplicationMapper applications;
    private final VerifiedOwnerMapper identities;
    private final FileReferenceValidator files;
    private final ReviewAuditService audit;
    private final OwnerIdentityHasher hasher;
    private final ObjectMapper json;

    /** 在账号锁内提交申请，仅允许未认证且没有待审申请的用户提交本人就绪材料。 */
    @Transactional
    public View submit(Submit input, BusinessActor actor) {
        if (applications.lockUser(actor.userId()) == null) throw fail(HttpStatus.UNAUTHORIZED, "账号不可用");
        if (applications.verifiedOwner(actor.userId()) != null || applications.selectCount(
                new LambdaQueryWrapper<OwnerApplication>().eq(OwnerApplication::getApplicantUserId, actor.userId())
                        .eq(OwnerApplication::getStatus, "PENDING")) > 0) {
            throw fail(HttpStatus.CONFLICT, "已有认证身份或待审核申请");
        }
        checkFiles(input.identityFileIds(), actor.userId());
        OwnerApplication application = new OwnerApplication();
        application.setApplicantUserId(actor.userId()); application.setLegalName(input.legalName().trim());
        application.setIdentityFileIdsJson(json.writeValueAsString(input.identityFileIds())); application.setStatus("PENDING");
        applications.insert(application);
        return view(applications.selectById(application.getId()));
    }

    /** 查询本人申请的有界分页，避免用户读取其他人的材料。 */
    public PageResult<View> mine(BusinessActor actor, int page, int size) {
        return page(new LambdaQueryWrapper<OwnerApplication>().eq(OwnerApplication::getApplicantUserId, actor.userId()), page, size);
    }

    /** 管理员按审核状态读取申请队列。 */
    public PageResult<View> queue(BusinessActor actor, String status, int page, int size) {
        actor.require("ADMIN");
        if (!Set.of("PENDING", "APPROVED", "REJECTED").contains(status)) throw fail(HttpStatus.BAD_REQUEST, "审核状态不合法");
        return page(new LambdaQueryWrapper<OwnerApplication>().eq(OwnerApplication::getStatus, status), page, size);
    }

    /** 锁定待审申请，拒绝自审；复核材料后原子提交身份、角色、审核决定和历史。 */
    @Transactional
    public View review(long id, Review input, BusinessActor actor) {
        actor.require("ADMIN");
        OwnerApplication application = applications.lock(id);
        if (application == null) throw fail(HttpStatus.NOT_FOUND, "申请不存在");
        if (application.getApplicantUserId() == actor.userId()) throw fail(HttpStatus.FORBIDDEN, "不能审核本人申请");
        if (!"PENDING".equals(application.getStatus())) throw fail(HttpStatus.CONFLICT, "申请已审核，请刷新");
        if (applications.lockUser(application.getApplicantUserId()) == null) throw fail(HttpStatus.CONFLICT, "申请人账号不可用");
        if (input.approve()) {
            checkFiles(Arrays.asList(json.readValue(application.getIdentityFileIdsJson(), Long[].class)), application.getApplicantUserId());
            String hash = hasher.hash(input.identityNumber());
            identities.ensure(hash, application.getLegalName());
            VerifiedOwner owner = identities.byHash(hash);
            if (!owner.getLegalName().equals(application.getLegalName())) throw fail(HttpStatus.CONFLICT, "已核实身份的姓名不一致，请人工核查");
            if (applications.verifiedOwner(application.getApplicantUserId()) != null) throw fail(HttpStatus.CONFLICT, "账号已有核实身份");
            applications.link(application.getApplicantUserId(), owner.getId());
            applications.grantOwner(application.getApplicantUserId());
            application.setVerifiedOwnerId(owner.getId());
        }
        application.setStatus(input.approve() ? "APPROVED" : "REJECTED");
        application.setReviewerUserId(actor.userId()); application.setReviewReason(input.reason().trim());
        application.setReviewedAt(Instant.now()); applications.updateById(application);
        audit.record("OWNER", id, 1, actor.userId(), application.getStatus(), application.getReviewReason());
        return view(application);
    }

    /** 校验材料数量、去重、用途与归属，审核时再次执行以防材料状态发生变化。 */
    private void checkFiles(List<Long> ids, long userId) {
        if (ids == null || ids.isEmpty() || ids.size() > 3 || new HashSet<>(ids).size() != ids.size()) {
            throw fail(HttpStatus.BAD_REQUEST, "身份材料数量不合法或重复");
        }
        ids.forEach(id -> files.require(id, userId, FilePurpose.OWNER_IDENTITY));
    }

    /** 执行固定排序和有界分页，返回经业务转换的申请数据。 */
    private PageResult<View> page(LambdaQueryWrapper<OwnerApplication> query, int page, int size) {
        PageResult.validate(page, size);
        long total = applications.selectCount(query);
        var rows = applications.selectList(query.orderByDesc(OwnerApplication::getId).last("LIMIT " + size + " OFFSET " + ((page-1)*size)));
        return new PageResult<>(rows.stream().map(this::view).toList(), page, size, total);
    }

    /** 组装本人或管理员可见的申请结果，不回传证件号码或身份摘要。 */
    private View view(OwnerApplication application) {
        return new View(application.getId(), application.getApplicantUserId(), application.getLegalName(),
                Arrays.asList(json.readValue(application.getIdentityFileIdsJson(), Long[].class)), application.getStatus(),
                application.getReviewReason(), application.getVerifiedOwnerId(), application.getCreatedAt(),
                application.getReviewedAt(), audit.history("OWNER", application.getId()));
    }

    /** 创建固定业务提示的HTTP异常。 */
    private ResponseStatusException fail(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
