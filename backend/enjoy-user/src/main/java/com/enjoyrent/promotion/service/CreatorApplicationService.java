package com.enjoyrent.promotion.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.transport.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorApplicationContracts.*;
import com.enjoyrent.promotion.mapper.CreatorApplicationMapper;
import com.enjoyrent.promotion.mapper.CreatorMapper;
import com.enjoyrent.promotion.model.CreatorApplicationRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static com.enjoyrent.common.business.BusinessRules.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class CreatorApplicationService {
    private static final Set<String> STATUSES = Set.of("PENDING", "REJECTED", "APPROVED");
    private static final Pattern OUTER_SPACE = Pattern.compile("^[\\s\\p{Z}\\uFEFF]+|[\\s\\p{Z}\\uFEFF]+$",
            Pattern.UNICODE_CHARACTER_CLASS);
    private final CreatorApplicationMapper applications;
    private final CreatorMapper creators;
    private final com.enjoyrent.identity.service.PublicProfiles profiles;
    private final InternalClient client;
    private final ObjectMapper json;

    @Transactional(readOnly=true)
    public Application mine(BusinessActor actor) {
        var latest = applications.latest(actor.userId());
        return latest == null ? null : view(latest, true);
    }

    @Transactional(readOnly=true)
    public PageResult<SamplePost> samples(BusinessActor actor, String q, int page, int size) {
        PageResult.validate(page, size);
        String query = clean(q);
        if (query.length() > 100) throw bad("搜索标题最多 100 字");
        var portfolio = client.call("promotion","/internal/portfolio",new Portfolio.Query(query,null,page,size),Portfolio.class);
        var items = portfolio.items().stream().map(p -> new SamplePost(p.id(),p.title(),p.body(),
                photos(p.photoIdsJson()),p.createdAt())).toList();
        return new PageResult<>(items,page,size,portfolio.total());
    }

    public Application submit(Submit input, BusinessActor actor) {
        String name = clean(input.displayName()), bio = clean(input.bio());
        String draftTitle = clean(input.draftTitle()), draftBody = clean(input.draftBody());
        if (name.isEmpty() || !input.agreeRules()) throw bad("请填写创作署名并同意推广规则");
        if (input.sampleType() == null || input.requestId() == null) throw bad("请确认样稿后重新提交");
        if (input.sampleType() == SampleType.DRAFT && (draftBody.isEmpty() || input.postId() != null))
            throw bad("现场样稿需要填写正文");
        if (input.sampleType() == SampleType.POST && (input.postId() == null || input.postId() <= 0))
            throw bad("请选择本人已发布的普通帖");

        Portfolio.Sample sample=null;
        if(input.sampleType()==SampleType.POST && applications.byRequest(actor.userId(),input.requestId().toString())==null) {
            sample=client.call("promotion","/internal/portfolio",new Portfolio.Query("",input.postId(),1,1),Portfolio.class)
                    .items().stream().findFirst().orElse(null);
        }
        if (applications.lockApplicant(actor.userId()) == null) throw missing();
        var previous = applications.byRequest(actor.userId(), input.requestId().toString());
        if (previous != null) {
            if (!previous.getDisplayName().equals(name) || !previous.getBio().equals(bio)
                    || previous.getSampleType() != input.sampleType() || !Objects.equals(previous.getPostId(), input.postId())
                    || !previous.getDraftTitle().equals(draftTitle) || !previous.getDraftBody().equals(draftBody))
                throw conflict("该提交标识已用于另一份申请");
            return view(previous, true);
        }
        if (applications.hasCreatorRole(actor.userId()) > 0) throw conflict("账号已开通创作者身份");
        var latest = applications.latest(actor.userId());
        if (latest != null && "PENDING".equals(latest.getStatus())) throw conflict("已有申请正在审核");

        var application = new CreatorApplicationRecord();
        application.setApplicantUserId(actor.userId());
        application.setRequestId(input.requestId().toString());
        application.setDisplayName(name);
        application.setBio(bio);
        application.setDraftTitle(draftTitle);
        application.setDraftBody(draftBody);
        application.setSampleType(input.sampleType());
        application.setRulesVersion(Portfolio.RULES);
        if (input.sampleType() == SampleType.POST) {
            var post = sample;
            if (post == null) throw bad("只能选择本人已发布的普通帖，请重新选择样稿");
            if (clean(post.body()).isEmpty()) throw bad("所选帖子缺少正文，请重新选择样稿");
            application.setPostId(post.id());
            application.setSampleTitle(post.title());
            application.setSampleBody(post.body());
            application.setPhotoIdsJson(post.photoIdsJson());
        } else {
            application.setSampleTitle(draftTitle);
            application.setSampleBody(draftBody);
            application.setPhotoIdsJson("[]");
        }
        applications.insert(application);
        return view(applications.find(application.getId()), true);
    }

    @Transactional(readOnly=true)
    public PageResult<Application> queue(String status, int page, int size, BusinessActor actor) {
        actor.require("ADMIN");
        PageResult.validate(page, size);
        if (!STATUSES.contains(status)) throw bad("审核状态不合法");
        var items = applications.queue(status, size, (page-1)*size).stream().map(a -> view(a, false)).toList();
        return new PageResult<>(items, page, size, applications.countQueue(status));
    }

    @Transactional(readOnly=true)
    public Application detail(long id, BusinessActor actor) {
        actor.require("ADMIN");
        var application = applications.find(id);
        if (application == null) throw missing();
        return view(application, false);
    }

    /** 审核锁与提交锁使用同一申请人行，档案、角色和审核结果在同一事务提交。 */
    public Application review(long id, Review input, BusinessActor actor) {
        actor.require("ADMIN");
        Long applicant = applications.applicant(id);
        if (applicant == null) throw missing();
        if (applicant == actor.userId()) throw forbidden();
        String reason = clean(input.reason());
        if (input.approve() == null) throw bad("请选择审核结果");
        if (!input.approve() && reason.isEmpty()) throw bad("请填写退回原因");
        applications.lockApplicant(applicant);
        var application = applications.find(id);
        if (!"PENDING".equals(application.getStatus())) throw conflict("该申请已审核，请刷新列表");
        String status = input.approve() ? "APPROVED" : "REJECTED";
        if (applications.decide(id, status, actor.userId(), reason.isEmpty() ? null : reason) != 1)
            throw conflict("该申请已审核，请刷新列表");
        if (input.approve()) {
            creators.saveProfile(applicant, application.getDisplayName(), application.getBio(), application.getRulesVersion());
            creators.grantRole(applicant);
            profiles.changed(applicant);
        }
        return view(applications.find(id), false);
    }

    private Application view(CreatorApplicationRecord a, boolean personal) {
        return new Application(a.getId(), a.getApplicantUserId(), a.getUsername(), a.getDisplayName(), a.getBio(),
                a.getSampleType(), a.getPostId(), a.getSampleTitle(), a.getSampleBody(), photos(a.getPhotoIdsJson()),
                personal ? a.getDraftTitle() : "", personal ? a.getDraftBody() : "", true, a.getRulesVersion(),
                a.getStatus(), a.getReviewReason(), a.getCreatedAt(), a.getReviewedAt());
    }

    private List<Long> photos(String ids) { return List.of(json.readValue(ids, Long[].class)); }
    private static String clean(String value) { return value == null ? "" : OUTER_SPACE.matcher(value).replaceAll(""); }
}
