package com.enjoyrent.catalog;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.catalog.dto.CatalogContracts;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.mapper.*;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.owner.dto.OwnerContracts;
import com.enjoyrent.owner.mapper.*;
import com.enjoyrent.owner.service.*;
import com.enjoyrent.wallet.QueryBudget;
import com.zaxxer.hikari.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 房东认证及房源的真实数据库集成测试，验证身份复用、审核原子性、并发、版本与访问边界。只加载数据和事务组件，使用随机独立库和虚构数据，关闭上下文即销毁测试库，不启动HTTP后端。 */
@SpringJUnitConfig(OwnerCatalogPersistenceIT.Config.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class OwnerCatalogPersistenceIT {
    @Autowired OwnerApplicationService owners;
    @Autowired PropertyService properties;
    @Autowired FileObjectMapper files;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired com.enjoyrent.infrastructure.cache.BusinessCache cache;
    private JdbcTemplate jdbc;
    private final List<Long> users = new ArrayList<>();
    private BusinessActor applicant, other, admin;
    private long identityFile, otherIdentity, back, otherBack, proof, otherProof, photo;

    /** 创建隔离账号和虚构文件记录，不读取真实身份材料或开发密钥。 */
    @BeforeEach
    void setup() {
        jdbc = new JdbcTemplate(dataSource);
        applicant = user("TENANT"); other = user("TENANT"); admin = user("ADMIN");
        identityFile = file(applicant.userId(), FilePurpose.OWNER_IDENTITY);
        otherIdentity = file(other.userId(), FilePurpose.OWNER_IDENTITY);
        proof = file(applicant.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        back = file(applicant.userId(), FilePurpose.OWNER_IDENTITY);
        otherBack = file(other.userId(), FilePurpose.OWNER_IDENTITY);
        otherProof = file(other.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        photo = file(applicant.userId(), FilePurpose.PUBLIC_IMAGE);
    }

    /** 只删除本用例随机账号关联的记录，按外键依赖顺序清理，不清空业务表。 */
    @AfterEach
    void cleanup() {
        List<Long> identities = new ArrayList<>();
        for (long user : users) jdbc.update("DELETE FROM property_post_favorite WHERE user_id=?",user);
        for (long user : users) {
            identities.addAll(jdbc.queryForList("SELECT verified_owner_id FROM owner_application WHERE applicant_user_id=? AND verified_owner_id IS NOT NULL", Long.class, user));
            jdbc.update("DELETE FROM owner_housing_application WHERE applicant_user_id=?",user);
            for (long id : jdbc.queryForList("SELECT id FROM rental_property WHERE owner_user_id=?", Long.class, user)) {
                jdbc.update("DELETE FROM review_event WHERE subject_type='PROPERTY' AND subject_id=?",id);
                jdbc.update("DELETE FROM property_revision WHERE property_id=?",id);
                jdbc.update("DELETE FROM rental_unit WHERE property_id=?",id);
                jdbc.update("DELETE FROM rental_property WHERE id=?",id);
            }
            for (long id : jdbc.queryForList("SELECT id FROM owner_application WHERE applicant_user_id=?",Long.class,user))
                jdbc.update("DELETE FROM review_event WHERE subject_type='OWNER' AND subject_id=?",id);
            jdbc.update("DELETE FROM owner_application WHERE applicant_user_id=?",user);
            jdbc.update("DELETE FROM owner_profile WHERE user_id=?",user);
            jdbc.update("DELETE FROM file_object WHERE uploader_user_id=?",user);
        }
        for (long identity : new HashSet<>(identities)) jdbc.update("DELETE FROM verified_owner WHERE id=?",identity);
        for (long user : users) { jdbc.update("DELETE FROM user_role WHERE user_id=?",user); jdbc.update("DELETE FROM app_user WHERE id=?",user); }
        users.clear();
    }

    /** 验证本人材料检查、单账号待审唯一性、审核授权与不可重复审核。 */
    @Test
    void ownerApprovalValidatesMaterialsAndGrantsRoleOnce() {
        status(400,()->owners.submit(form(otherIdentity,back,proof),applicant));
        var application = owners.submit(form(identityFile,back,proof),applicant);
        status(409,()->owners.submit(form(identityFile,back,proof),applicant));
        status(403,()->owners.review(application.id(),new OwnerContracts.Review(true,"核验通过",number()),applicant));
        status(403,()->owners.review(application.id(),new OwnerContracts.Review(true,"核验通过",number()),new BusinessActor(applicant.userId(),Set.of("ROLE_ADMIN"))));
        var approved = owners.review(application.id(),new OwnerContracts.Review(true,"虚构材料验证",number()),admin);
        assertThat(approved.status()).isEqualTo("APPROVED"); assertThat(approved.history()).hasSize(1);
        grants(applicant, 0);
        approveHousing(application.firstHousing().id());
        grants(applicant, 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='OWNER'",Integer.class,applicant.userId())).isEqualTo(1);
        status(409,()->owners.review(application.id(),new OwnerContracts.Review(false,"重复",null),admin));
        status(409,()->owners.submit(form(identityFile,back,proof),applicant));
    }

    /** 验证拒绝后可重新申请，同一已核实证件在不同账号上复用稳定产权人ID。 */
    @Test
    void rejectionAllowsResubmissionAndIdentityIsSharedAcrossAccounts() {
        var first = owners.submit(form(identityFile,back,proof),applicant);
        owners.review(first.id(),new OwnerContracts.Review(false,"材料需补充",null),admin);
        long verified = approve(applicant, identityFile);
        long shared = approve(other, otherIdentity);
        assertThat(shared).isEqualTo(verified);
        var history = QueryBudget.read(jdbc,transactions,4,()->owners.mine(applicant,1,10));
        assertThat(history.total()).isEqualTo(2);
        assertThat(history.items()).extracting(OwnerContracts.View::status).containsExactly("APPROVED","REJECTED");
        assertThat(history.items()).allSatisfy(row -> {
            assertThat(row.firstHousing().applicantUserId()).isEqualTo(applicant.userId());
            assertThat(row.firstHousing().identityApplicationId()).isEqualTo(row.id());
            assertThat(row.history()).hasSize(1);
            assertThat(row.history().getFirst().getDecision()).isEqualTo(row.status());
        });
        var reviewed = QueryBudget.read(jdbc,transactions,4,()->owners.queue(admin,"APPROVED",1,10));
        assertThat(reviewed.items()).extracting(OwnerContracts.View::applicantUserId)
                .containsExactly(other.userId(),applicant.userId());
        assertThat(QueryBudget.read(jdbc,transactions,2,()->owners.queue(admin,"APPROVED",3,1)).items()).isEmpty();
        assertThat(QueryBudget.read(jdbc,transactions,2,()->owners.housingQueue(admin,"APPROVED",1,10)).total()).isEqualTo(2);
    }

    /** 历史库的外键只保证身份申请存在。不能因此把另一个申请人的产权材料返给当前用户或准予通过。 */
    @Test void mismatchedFirstHousingIsNeverDisclosedOrApproved() {
        var identity = owners.submit(form(identityFile,back,proof),applicant);
        var first = identity.firstHousing().id();
        jdbc.update("UPDATE owner_housing_application SET applicant_user_id=? WHERE id=?",other.userId(),first);
        try {
            assertThat(owners.mine(applicant,1,10).items().getFirst().firstHousing()).isNull();
            assertThat(owners.queue(admin,"PENDING",1,10).items().getFirst().firstHousing()).isNull();
            status(409,()->owners.review(identity.id(),new OwnerContracts.Review(true,"核对申请",number()),admin));
            status(409,()->owners.reviewHousing(first,new OwnerContracts.HousingReview(true,"核对产权"),admin));
            assertThat(owners.housingQueue(admin,"PENDING",1,10).total()).isOne();
            grants(applicant,0);
            grants(other,0);
        } finally {
            jdbc.update("UPDATE owner_housing_application SET applicant_user_id=? WHERE id=?",applicant.userId(),first);
        }
    }

    /** 验证账号身份、OWNER角色与审核历史随外层事务共同回滚，没有部分授予。 */
    @Test
    void approvalRollsBackIdentityRoleAndAuditTogether() {
        var application=owners.submit(form(identityFile,back,proof),applicant);
        approveHousing(application.firstHousing().id());
        new TransactionTemplate(transactions).execute(state->{
            owners.review(application.id(),new OwnerContracts.Review(true,"回滚测试",number()),admin);
            state.setRollbackOnly(); return null;
        });
        assertThat(jdbc.queryForObject("SELECT status FROM owner_application WHERE id=?",String.class,application.id())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM owner_profile WHERE user_id=?",Integer.class,applicant.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='OWNER'",Integer.class,applicant.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_event WHERE subject_type='OWNER' AND subject_id=?",Integer.class,application.id())).isZero();
    }

    /** 并发审核同一申请只能有一个决定成功，第二个得到冲突而非覆盖。 */
    @Test
    void concurrentReviewsHaveOnlyOneWinner() throws Exception {
        var application=owners.submit(form(identityFile,back,proof),applicant);
        CountDownLatch start=new CountDownLatch(1);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            Callable<Integer> work=()->{start.await();try{owners.review(application.id(),new OwnerContracts.Review(true,"并发核验",number()),admin);return 200;}catch(ResponseStatusException e){return e.getStatusCode().value();}};
            Future<Integer> one=pool.submit(work),two=pool.submit(work);start.countDown();
            assertThat(List.of(one.get(8,TimeUnit.SECONDS),two.get(8,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_event WHERE subject_type='OWNER' AND subject_id=?",Integer.class,application.id())).isEqualTo(1);
    }

    /** 验证房源从草稿到上架、编辑下架、重新审核的完整状态及公开字段隔离。 */
    @Test
    void propertyLifecycleRetainsSnapshotsAndHidesPrivateData() {
        approve(applicant,identityFile); BusinessActor owner=owner(applicant);
        var draft=properties.create(content(),owner);
        status(404,()->properties.publicDetail(draft.id()));
        var pending=properties.submit(draft.id(),new CatalogContracts.Version(draft.version()),owner);
        status(409,()->properties.edit(draft.id(),new CatalogContracts.Edit(pending.version(),content()),owner));
        var approved=properties.review(draft.id(),new CatalogContracts.Review(pending.version(),true,"产权和地址核对通过"),admin);
        status(404,()->properties.publicDetail(draft.id()));
        var published=properties.publish(draft.id(),new CatalogContracts.Publication(approved.version(),true),owner);
        var visible=properties.publicDetail(draft.id());
        assertThat(visible.address()).isNull();assertThat(visible.ownershipFileId()).isNull();assertThat(visible.history()).isEmpty();
        assertThat(properties.browse("测试城","WHOLE","测试好房",1,12).items()).extracting(CatalogContracts.View::id).contains(draft.id());
        long unit=visible.units().getFirst().id();
        var edited=properties.edit(draft.id(),new CatalogContracts.Edit(published.version(),content()),owner);
        assertThat(edited.revisionNumber()).isEqualTo(2);assertThat(edited.published()).isFalse();
        assertThat(edited.units().getFirst().id()).isEqualTo(unit);
        status(404,()->properties.publicDetail(draft.id()));
        var history=properties.history(draft.id(),owner,false,1,10);
        assertThat(history.items()).hasSize(2);
        assertThat(history.items().getLast().snapshot().input().address()).isEqualTo("测试街1号（虚构）");
        assertThat(edited.history()).hasSize(1);
    }

    /** 验证越权、旧版本、模式切换和非法对象结构均被拒绝。 */
    @Test
    void propertyAuthorizationVersionAndModeAreEnforced() {
        approve(applicant,identityFile);var owner=owner(applicant);var draft=properties.create(content(),owner);
        status(403,()->properties.create(content(),applicant));
        status(404,()->properties.detail(draft.id(),owner(other),false));
        status(404,()->properties.edit(draft.id(),new CatalogContracts.Edit(99L,content()),owner(other)));
        status(409,()->properties.edit(draft.id(),new CatalogContracts.Edit(99L,content()),owner));
        var base=content();
        var room=new CatalogContracts.Write(CatalogContracts.RentalMode.ROOM,base.title(),base.city(),base.district(),base.community(),base.address(),base.description(),proof,List.of(photo),List.of(new CatalogContracts.UnitInput("R1","房间",BigDecimal.TEN,100000)));
        status(409,()->properties.edit(draft.id(),new CatalogContracts.Edit(draft.version(),room),owner));
        var invalid=new CatalogContracts.Write(base.rentalMode(),base.title(),base.city(),base.district(),base.community(),base.address(),base.description(),proof,List.of(photo),List.of(new CatalogContracts.UnitInput("R1","错误整租",BigDecimal.TEN,100000)));
        status(400,()->properties.create(invalid,owner));
        var pending=properties.submit(draft.id(),new CatalogContracts.Version(0L),owner);
        status(403,()->properties.review(draft.id(),new CatalogContracts.Review(pending.version(),true,"自审"),new BusinessActor(applicant.userId(),Set.of("ROLE_ADMIN"))));
    }

    /** 验证分间对象具有不同稳定ID，拒绝重复编码、他人产权材料及失效图片。 */
    @Test
    void roomObjectsAndMaterialsAreValidated() {
        approve(applicant,identityFile);var owner=owner(applicant);var base=content();
        var rooms=List.of(new CatalogContracts.UnitInput("R1","南卧",BigDecimal.TEN,100000),new CatalogContracts.UnitInput("R2","北卧",BigDecimal.TEN,90000));
        var data=new CatalogContracts.Write(CatalogContracts.RentalMode.ROOM,base.title(),base.city(),base.district(),base.community(),base.address(),base.description(),proof,List.of(photo),rooms);
        var result=properties.create(data,owner);
        assertThat(result.units()).hasSize(2);assertThat(result.units().getFirst().id()).isNotEqualTo(result.units().getLast().id());
        var duplicate=new CatalogContracts.Write(data.rentalMode(),data.title(),data.city(),data.district(),data.community(),data.address(),data.description(),proof,List.of(photo),List.of(rooms.getFirst(),rooms.getFirst()));
        status(400,()->properties.create(duplicate,owner));
        jdbc.update("UPDATE file_object SET status='FAILED' WHERE id=?",photo);
        status(400,()->properties.submit(result.id(),new CatalogContracts.Version(result.version()),owner));
    }

    /** 验证公开详情只展示已上架版本，分间调整后保留房间的编号不变，移除的房间不可再访问。 */
    @Test
    void unitDetailFollowsPublishedRevisionAndStableRoomId() {
        approve(applicant, identityFile);
        var actor = owner(applicant);
        long secondPhoto = file(actor.userId(), FilePurpose.PUBLIC_IMAGE);
        var eastDetails = new UnitDetails("朝东", "窗边书桌", List.of(photo), FacilityUse.SHARED, FacilityUse.SHARED, true, FacilityUse.SHARED);
        var southDetails = new UnitDetails("朝南", "独立阳台", List.of(secondPhoto), FacilityUse.PRIVATE, FacilityUse.PRIVATE, false, FacilityUse.NONE);
        var east = new UnitInput("EAST", "东卧", BigDecimal.TEN, 123456, eastDetails);
        var south = new UnitInput("SOUTH", "南卧", new BigDecimal("24.75"), 287654, southDetails);
        var draft = properties.create(rooms(east, south), actor);
        long eastId = draft.units().getFirst().id(), southId = draft.units().getLast().id();
        status(404, () -> properties.publicUnit(draft.id(), southId));
        var published = publish(draft, actor);
        var view = properties.publicUnit(draft.id(), southId);
        assertThat(view.unit().details()).isEqualTo(southDetails);
        assertThat(view.unit().monthlyRentFen()).isEqualTo(287654);
        assertThat(view.otherRooms()).containsExactly(new OtherRoom(eastId, east.name(), east.area(), east.monthlyRentFen(), photo));
        assertThat(properties.publicUnit(draft.id(), eastId).unit().details()).isEqualTo(eastDetails);
        for (var invalidPhotos : List.of(List.of(proof), List.of(file(other.userId(), FilePurpose.PUBLIC_IMAGE)), List.of(photo, photo))) {
            var invalid = new UnitDetails(null, null, invalidPhotos, null, null, null, null);
            status(400, () -> properties.edit(draft.id(), new Edit(published.version(), rooms(
                    east, new UnitInput("SOUTH", "南卧", south.area(), south.monthlyRentFen(), invalid))), actor));
        }
        var edited = properties.edit(draft.id(), new Edit(published.version(), rooms(south)), actor);
        assertThat(edited.units().getFirst().id()).isEqualTo(southId);
        publish(edited, actor);
        status(404, () -> properties.publicUnit(draft.id(), eastId));
        assertThat(properties.publicUnit(draft.id(), southId).otherRooms()).isEmpty();
    }

    /** 将给定的出租单元和测试房东的证明、图片组合成分间房源申请。 */
    private Write rooms(UnitInput... rooms) {
        var base = content();
        return new Write(RentalMode.ROOM, base.title(), base.city(), base.district(), base.community(), base.address(),
                base.description(), proof, List.of(photo), List.of(rooms));
    }

    /** 依次由房东提交、管理员审核、房东上架，每一步均使用前一步返回的房源版本。 */
    private View publish(View draft, BusinessActor actor) {
        var pending = properties.submit(draft.id(), new Version(draft.version()), actor);
        var approved = properties.review(draft.id(), new Review(pending.version(), true, "测试资料通过审核"), admin);
        return properties.publish(draft.id(), new Publication(approved.version(), true), actor);
    }

    /** 即使有管理员身份，已核实为同一产权人的另一个账号也不能替本人审批。 */
    @Test void verifiedOwnerCannotReviewTheirOtherAccount() {
        approve(other,otherIdentity);
        var reviewer=new BusinessActor(other.userId(),Set.of("ROLE_ADMIN","ROLE_OWNER"));
        var submitted=owners.submit(form(identityFile,back,proof),applicant);
        var identityDecision=new OwnerContracts.Review(true,"核对同一身份",number());
        var applicantReviewer = new BusinessActor(applicant.userId(), Set.of("ROLE_ADMIN"));
        assertThat(owners.housingQueue(applicantReviewer, "PENDING", 1, 10).items().getFirst().reviewBlocked()).isTrue();
        assertThat(owners.housingQueue(reviewer, "PENDING", 1, 10).items().getFirst().reviewBlocked()).isFalse();
        status(403,()->owners.review(submitted.id(),identityDecision,reviewer));
        owners.review(submitted.id(),identityDecision,admin);
        var housingDecision=new OwnerContracts.HousingReview(true,"核对申请人提交的产权信息");
        var pendingHousing = QueryBudget.read(jdbc, transactions, 2, () -> owners.housingQueue(reviewer, "PENDING", 1, 10));
        assertThat(pendingHousing.items()).extracting(OwnerContracts.HousingView::reviewBlocked).containsExactly(true);
        assertThat(owners.housingQueue(admin, "PENDING", 1, 10).items().getFirst().reviewBlocked()).isFalse();
        status(403,()->owners.reviewHousing(submitted.firstHousing().id(),housingDecision,reviewer));
        approveHousing(submitted.firstHousing().id());
        var draft=properties.create(content(),owner(applicant));
        var pending=properties.submit(draft.id(),new CatalogContracts.Version(draft.version()),owner(applicant));
        var decision=new CatalogContracts.Review(pending.version(),true,"核对房源与产权信息");
        var queue = QueryBudget.read(jdbc, transactions, 4, () -> properties.managed(reviewer, true, "PENDING", 1, 10));
        assertThat(queue.items()).extracting(View::reviewBlocked).containsExactly(true);
        assertThat(properties.managed(applicantReviewer, true, "PENDING", 1, 10).items().getFirst().reviewBlocked()).isTrue();
        assertThat(properties.managed(admin, true, "PENDING", 1, 10).items().getFirst().reviewBlocked()).isFalse();
        status(403,()->properties.review(pending.id(),decision,reviewer));
        assertThat(properties.review(pending.id(),decision,admin).status()).isEqualTo("APPROVED");
        long deed = file(applicant.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        var materials = new OwnerContracts.HousingMaterials(List.of(deed), "第二套虚构产权号", "虚构测试楼二单元601");
        var extra = owners.addHousing(new OwnerContracts.AddHousing(materials, UUID.randomUUID()), owner(applicant));
        var otherQueue = QueryBudget.read(jdbc, transactions, 2, () -> owners.housingQueue(reviewer, "PENDING", 1, 10));
        assertThat(otherQueue.items()).extracting(OwnerContracts.HousingView::id).containsExactly(extra.id());
        assertThat(otherQueue.items().getFirst().reviewBlocked()).isTrue();
        assertThat(extra.reviewBlocked()).isNull();
        status(403, () -> owners.reviewHousing(extra.id(), housingDecision, reviewer));
        assertThat(owners.reviewHousing(extra.id(), housingDecision, admin).status()).isEqualTo("APPROVED");
    }

    /** 先审产权时身份尚未确定。身份审核发现前一审核人属于本人后，保留原决定并允许驳回后重报。 */
    @Test
    void housingFirstCannotGrantOwnerWhenEarlierReviewerIsTheSameVerifiedOwner() {
        long verified = approve(other, otherIdentity);
        var reviewer = new BusinessActor(other.userId(), Set.of("ROLE_ADMIN", "ROLE_OWNER"));
        var group = owners.submit(form(identityFile, back, proof), applicant);
        long housingId = group.firstHousing().id();
        owners.reviewHousing(housingId, new OwnerContracts.HousingReview(true, "先核对产权材料"), reviewer);
        var before = owners.mine(applicant, 1, 10).items().getFirst();
        assertThat(before.firstHousing().status()).isEqualTo("APPROVED");
        assertThat(before.firstHousing().reviewReason()).isEqualTo("先核对产权材料");
        assertThat(before.firstHousing().reviewedAt()).isNotNull();

        var decision = new OwnerContracts.Review(true, "核对身份信息", number());
        status(409, () -> owners.review(group.id(), decision, admin));
        var unchanged = owners.mine(applicant, 1, 10).items().getFirst();
        assertThat(unchanged).usingRecursiveComparison().isEqualTo(before);
        assertThat(unchanged.status()).isEqualTo("PENDING");
        assertThat(unchanged.verifiedOwnerId()).isNull();
        assertThat(unchanged.history()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT reviewer_user_id FROM owner_housing_application WHERE id=?",
                Long.class, housingId)).isEqualTo(other.userId());
        grants(applicant, 0);

        owners.review(group.id(), new OwnerContracts.Review(false, "产权审核人需要回避，请重新申请", null), admin);
        assertThat(approve(applicant, identityFile)).isEqualTo(verified);
        grants(applicant, 1);
        var available = owners.myHousing(owner(applicant), true, 1, 10);
        assertThat(available.total()).isOne();
        assertThat(available.items().getFirst().id()).isNotEqualTo(housingId);
    }

    /** 身份先审后，原审核人又绑定了同一产权人。产权批准应回滚，原身份决定和审计不变。 */
    @Test
    void identityFirstRechecksReviewerWhoLaterBecameTheSameVerifiedOwner() {
        var group = owners.submit(form(identityFile, back, proof), applicant);
        var reviewer = new BusinessActor(other.userId(), Set.of("ROLE_ADMIN"));
        owners.review(group.id(), new OwnerContracts.Review(true, "先核对身份材料", number()), reviewer);
        var before = owners.mine(applicant, 1, 10).items().getFirst();
        assertThat(before.status()).isEqualTo("APPROVED");
        assertThat(before.history()).hasSize(1);
        assertThat(before.history().getFirst().getReviewerUserId()).isEqualTo(other.userId());
        assertThat(approve(other, otherIdentity)).isEqualTo(before.verifiedOwnerId());

        status(409, () -> approveHousing(group.firstHousing().id()));
        var unchanged = owners.mine(applicant, 1, 10).items().getFirst();
        assertThat(unchanged).usingRecursiveComparison().isEqualTo(before);
        assertThat(unchanged.firstHousing().status()).isEqualTo("PENDING");
        assertThat(unchanged.firstHousing().reviewedAt()).isNull();
        grants(applicant, 0);

        owners.reviewHousing(group.firstHousing().id(),
                new OwnerContracts.HousingReview(false, "身份审核人需要回避，请重新申请"), admin);
        assertThat(approve(applicant, identityFile)).isEqualTo(before.verifiedOwnerId());
        grants(applicant, 1);
    }

    /** 同一核实产权人的其他账号不能把同一地址重复创建为另一套住房或另一种出租方式。 */
    @Test
    void sameVerifiedOwnerCannotDuplicatePhysicalAddressAcrossAccounts() {
        approve(applicant,identityFile);approve(other,otherIdentity);properties.create(content(),owner(applicant));
        long otherPhoto=file(other.userId(),FilePurpose.PUBLIC_IMAGE);
        var base=content();var duplicate=new CatalogContracts.Write(CatalogContracts.RentalMode.ROOM,base.title(),base.city(),base.district(),base.community(),base.address(),base.description(),otherProof,List.of(otherPhoto),
                List.of(new CatalogContracts.UnitInput("R1","房间",BigDecimal.TEN,100000)));
        assertThatThrownBy(()->properties.create(duplicate,owner(other))).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    /** 已认证住房锁定产权，旧房源仍可补传清晰证明，均不能通过编辑换成另一套住房。 */
    @Test
    void legacyDraftCanRefreshProofAtOriginalAddress() {
        approve(applicant, identityFile);
        var actor = owner(applicant);
        var base = content();
        var draft = properties.create(base, actor);
        long replacement = file(actor.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        var changed = new CatalogContracts.Write(base.rentalMode(), base.title(), base.city(), base.district(), base.community(),
                base.address(), base.description(), replacement, base.photoFileIds(), base.units());
        status(409, () -> properties.edit(draft.id(), new CatalogContracts.Edit(draft.version(), changed), actor));
        jdbc.update("DELETE FROM owner_housing_application WHERE rental_property_id=?", draft.id());
        var repaired = properties.edit(draft.id(), new CatalogContracts.Edit(draft.version(), changed), actor);
        assertThat(repaired.housingApplicationId()).isNull();
        assertThat(repaired.ownershipFileId()).isEqualTo(replacement);
        var moved = new CatalogContracts.Write(base.rentalMode(), base.title(), base.city(), base.district(), base.community(),
                "另一栋测试住房", base.description(), replacement, base.photoFileIds(), base.units());
        status(409, () -> properties.edit(draft.id(), new CatalogContracts.Edit(repaired.version(), moved), actor));
    }

    /** 构造只用于测试的账号及角色。 */
    private BusinessActor user(String role) {
        String name="oc_it_"+UUID.randomUUID().toString().replace("-","").substring(0,16);
        jdbc.update("INSERT INTO app_user(username,password_hash,enabled) VALUES(?,'test-only',TRUE)",name);
        long id=jdbc.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,name);
        jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);users.add(id);
        return new BusinessActor(id,Set.of("ROLE_"+role));
    }

    /** 创建虚构就绪材料记录，仅供引用和权限测试，不写磁盘。 */
    private long file(long user,FilePurpose purpose) {
        FileObject file=new FileObject();file.setUploaderUserId(user);file.setStorageKey(purpose.visibility().name().toLowerCase(Locale.ROOT)+"/"+UUID.randomUUID()+".png");
        file.setOriginalFilename("fictional.png");file.setMediaType("image/png");file.setSizeBytes(10L);file.setSha256("0".repeat(64));
        file.setPurpose(purpose.name());file.setVisibility(purpose.visibility().name());file.setStatus("READY");files.insert(file);return file.getId();
    }

    /** 提交并通过指定账号的虚构身份申请，复用当前用例的虚构号码。 */
    private long approve(BusinessActor user,long file) {
        var application=owners.submit(form(file,user.equals(applicant)?back:otherBack,user.equals(applicant)?proof:otherProof),user);
        approveHousing(application.firstHousing().id());
        grants(user, 0);
        return owners.review(application.id(),new OwnerContracts.Review(true,"虚构资料核验",number()),admin).verifiedOwnerId();
    }

    /** 构造两面身份证和三项产权资料的虚构首次申请。 */
    private OwnerContracts.Submit form(long front, long reverse, long deed) {
        return new OwnerContracts.Submit("虚构测试姓名", List.of(front, reverse),
                new OwnerContracts.HousingMaterials(List.of(deed), "虚构证号", content().address()), UUID.randomUUID());
    }

    /** 产权队列单独通过本套住房。 */
    private void approveHousing(long id) {
        owners.reviewHousing(id, new OwnerContracts.HousingReview(true, "已核对权利人、单独所有和证载信息"), admin);
    }

    /** 同时检查角色与身份关联，避免有一项提前写入。 */
    private void grants(BusinessActor user, int count) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM owner_profile WHERE user_id=?", Integer.class, user.userId())).isEqualTo(count);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='OWNER'", Integer.class, user.userId())).isEqualTo(count);
    }

    /** 在随机隔离库中令第二个实际 INSERT 抛错，验证身份申请随同回滚，原请求可重试。 */
    @Test
    void secondInsertFailureRollsBackBothApplications() {
        var request = form(identityFile, back, proof);
        jdbc.execute("CREATE TRIGGER fail_housing_insert BEFORE INSERT ON owner_housing_application FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture_second_insert'");
        try {
            assertThatThrownBy(() -> owners.submit(request, applicant)).hasStackTraceContaining("fixture_second_insert");
        } finally {
            jdbc.execute("DROP TRIGGER fail_housing_insert");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM owner_application WHERE applicant_user_id=?", Integer.class, applicant.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM owner_housing_application WHERE applicant_user_id=?", Integer.class, applicant.userId())).isZero();
        var saved = owners.submit(request, applicant);
        assertThat(saved.firstHousing().identityApplicationId()).isEqualTo(saved.id());
        assertThat(saved.firstHousing().status()).isEqualTo("PENDING");
        assertThat(owners.submit(request, applicant).id()).isEqualTo(saved.id());
        status(409, () -> owners.submit(new OwnerContracts.Submit("另一姓名", request.identityFileIds(), request.housing(), request.requestId()), applicant));
        assertThat(owners.mine(applicant,1,10).total()).isOne();
    }

    /** 同时发送同一提交标识只能写入一组待审申请。 */
    @Test
    void concurrentSubmissionsReturnSameGroup() throws Exception {
        var input = form(identityFile, back, proof);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<OwnerContracts.View> submit = () -> { start.await(); return owners.submit(input, applicant); };
            var one = pool.submit(submit);
            var two = pool.submit(submit);
            start.countDown();
            var first = one.get(10, TimeUnit.SECONDS);
            var second = two.get(10, TimeUnit.SECONDS);
            assertThat(second.id()).isEqualTo(first.id());
            assertThat(second.firstHousing().id()).isEqualTo(first.firstHousing().id());
        }
        assertThat(owners.mine(applicant,1,10).total()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM owner_housing_application WHERE applicant_user_id=?",Integer.class,applicant.userId())).isOne();
    }

    /** 产权先通过时不授权；双项完成后新增住房只创建产权记录，并且每套只能发布一次。 */
    @Test
    void housingFirstThenAdditionalHousingReusesOnlyPropertyCertification() {
        var request = form(identityFile, back, proof);
        var group = owners.submit(request, applicant);
        status(403, () -> owners.reviewHousing(group.firstHousing().id(), new OwnerContracts.HousingReview(true, "自审"),
                new BusinessActor(applicant.userId(),Set.of("ROLE_ADMIN"))));
        approveHousing(group.firstHousing().id());
        grants(applicant, 0);
        var owner = owner(applicant);
        var secondProof = file(owner.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        var materials = new OwnerContracts.HousingMaterials(List.of(secondProof), "虚构证号二", "虚构二栋三单元401");
        var extra = new OwnerContracts.AddHousing(materials, UUID.randomUUID());
        status(403, () -> owners.addHousing(extra, owner));
        owners.review(group.id(), new OwnerContracts.Review(true, "身份核实", number()), admin);
        grants(applicant, 1);
        assertThat(owners.submit(request, applicant).id()).isEqualTo(group.id());
        status(400, () -> owners.addHousing(new OwnerContracts.AddHousing(new OwnerContracts.HousingMaterials(List.of(otherProof),
                "另一证号", "另一坐落"), UUID.randomUUID()), owner));
        var addition = owners.addHousing(extra, owner);
        assertThat(addition.identityApplicationId()).isNull();
        assertThat(addition.legalName()).isEqualTo(group.legalName());
        assertThat(owners.addHousing(extra, owner).id()).isEqualTo(addition.id());
        assertThat(owners.mine(owner, 1, 10).total()).isOne();
        var base = content();
        var listing = new CatalogContracts.Write(base.rentalMode(), base.title(), base.city(), base.district(), base.community(),
                materials.propertyLocation(), base.description(), secondProof, base.photoFileIds(), base.units());
        status(409, () -> properties.create(listing, owner));
        approveHousing(addition.id());
        assertThat(owners.myHousing(owner, true, 1, 10).total()).isEqualTo(2);
        properties.create(listing, owner);
        assertThat(owners.myHousing(owner, true, 1, 10).items()).extracting(OwnerContracts.HousingView::id).containsExactly(group.firstHousing().id());
        status(409, () -> properties.create(listing, owner));
    }

    /** 两条房源从同一页取不同版本、审核事件及产权记录，公开列表与收藏始终不能返回管理数据。 */
    @Test void publicFavoritesAndManagedPagesUseBoundedQueriesAndSeparatePrivateFields() {
        approve(applicant,identityFile);
        var landlord = owner(applicant);
        var first = publish(properties.create(content(),landlord),landlord);
        long deed = file(landlord.userId(),FilePurpose.PROPERTY_OWNERSHIP);
        var materials = new OwnerContracts.HousingMaterials(List.of(deed),"虚构证号二","虚构测试楼二单元501");
        var additional = owners.addHousing(new OwnerContracts.AddHousing(materials,UUID.randomUUID()),landlord);
        approveHousing(additional.id());
        var base = content();
        var secondWrite = new Write(base.rentalMode(),"测试好房第二套",base.city(),base.district(),base.community(),
                materials.propertyLocation(),base.description(),deed,base.photoFileIds(),base.units());
        var second = publish(properties.create(secondWrite,landlord),landlord);
        var edited = properties.edit(second.id(),new Edit(second.version(),secondWrite),landlord);
        var latest = publish(edited,landlord);
        var a = properties.publicDetail(first.id());
        var b = properties.publicDetail(second.id());
        assertThat(b.revisionNumber()).isEqualTo(2);
        assertThat(b.address()).isNull();
        assertThat(b.housingApplicationId()).isNull();
        assertThat(b.ownershipFileId()).isNull();
        assertThat(b.history()).isEmpty();
        var before = cache.metrics().get("sourceReads");
        var publicPage = QueryBudget.read(jdbc,transactions,2,()->properties.browse("测试城","WHOLE","测试好房",1,12));
        assertThat(publicPage.total()).isEqualTo(2);
        assertThat(publicPage.items()).containsExactly(b,a);
        assertThat(properties.browse("测试城","WHOLE","第二套",1,12).items()).containsExactly(b);
        assertThat(properties.browse("测试城","ROOM","",1,12).items()).isEmpty();
        jdbc.update("""
                INSERT INTO property_post_favorite(property_id,user_id,created_at) VALUES
                (?,?,UTC_TIMESTAMP(3)),(?,?,UTC_TIMESTAMP(3)-INTERVAL 1 DAY)
                """,first.id(),other.userId(),second.id(),other.userId());
        var favorites = QueryBudget.read(jdbc,transactions,2,()->properties.favorites(other,1,12));
        assertThat(favorites.total()).isEqualTo(2);
        assertThat(favorites.items()).containsExactly(a,b);
        assertThat(properties.favorites(other,2,1).items()).containsExactly(b);
        assertThat(properties.favorites(admin,1,12).total()).isZero();
        assertThat(cache.metrics().get("sourceReads")).isEqualTo(before);
        var own = QueryBudget.read(jdbc,transactions,4,()->properties.managed(landlord,false,"",1,12));
        var review = QueryBudget.read(jdbc,transactions,4,()->properties.managed(admin,true,"APPROVED",1,12));
        assertThat(own.total()).isEqualTo(2);
        assertThat(own.items()).extracting(View::id).containsExactly(second.id(),first.id());
        assertThat(own.items().getFirst().history()).extracting(event -> event.getRevisionNumber()).containsExactly(1,2);
        assertThat(own.items().getFirst().housingApplicationId()).isEqualTo(additional.id());
        assertThat(own.items().getLast().ownershipFileId()).isEqualTo(proof);
        assertThat(own.items()).allSatisfy(home -> assertThat(home.reviewBlocked()).isNull());
        assertThat(publicPage.items()).allSatisfy(home -> assertThat(home.reviewBlocked()).isNull());
        var expectedReview = new com.enjoyrent.common.api.PageResult<>(
                own.items().stream().map(home -> home.withReviewBlocked(false)).toList(),
                own.page(), own.size(), own.total());
        assertThat(review).usingRecursiveComparison().isEqualTo(expectedReview);
        assertThat(own.items().getFirst()).usingRecursiveComparison().isEqualTo(properties.detail(second.id(),landlord,false));
        assertThat(QueryBudget.read(jdbc,transactions,2,()->properties.managed(owner(other),false,"",1,12)).total()).isZero();
        assertThat(properties.managed(landlord,false,"",2,1).items()).extracting(View::id).containsExactly(first.id());
        status(403,()->properties.managed(landlord,true,"APPROVED",1,12));
        properties.publish(second.id(),new Publication(latest.version(),false),landlord);
        assertThat(properties.browse("测试城","WHOLE","",1,12).items()).containsExactly(a);
        assertThat(properties.favorites(other,1,12).items()).containsExactly(a);
        assertThat(properties.managed(admin,true,"APPROVED",1,12).total()).isEqualTo(2);
    }

    /** 两个审核员并发处理同组的两个队列，提交后准确建立一次授权。 */
    @Test
    void concurrentIdentityAndHousingReviewsGrantOnce() throws Exception {
        var group = owners.submit(form(identityFile, back, proof), applicant);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {start.await(); return owners.review(group.id(), new OwnerContracts.Review(true,"身份核实",number()),admin);});
            var second = pool.submit(() -> {start.await(); approveHousing(group.firstHousing().id()); return true;});
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        grants(applicant, 1);
    }

    /** 旧申请须补齐首套，并禁止将不同批次中通过的单项组合授权。 */
    @Test
    void legacyPendingCompletesAtomicallyAndDecisionsNeverCrossGroups() {
        jdbc.update("INSERT INTO owner_application(applicant_user_id,legal_name,identity_file_ids_json,status) VALUES(?,?,JSON_ARRAY(?),'PENDING')",
                applicant.userId(),"历史姓名",identityFile);
        long oldId = owners.mine(applicant,1,10).items().getFirst().id();
        status(409, () -> owners.review(oldId, new OwnerContracts.Review(true,"待补材料",number()),admin));
        var first = owners.submit(form(identityFile, back, proof), applicant);
        assertThat(first.id()).isEqualTo(oldId);
        owners.review(oldId, new OwnerContracts.Review(false,"身份未通过",null),admin);
        approveHousing(first.firstHousing().id());
        var next = owners.submit(form(identityFile, back, proof), applicant);
        owners.review(next.id(), new OwnerContracts.Review(true,"身份通过",number()),admin);
        owners.reviewHousing(next.firstHousing().id(),new OwnerContracts.HousingReview(false,"坐落资料不符"),admin);
        grants(applicant, 0);
    }

    /** 返回当前用例专属、无现实含义的18位格式测试号码。 */
    private String number() { return String.format(Locale.ROOT,"000000%012d",applicant.userId()); }

    /** 构造已完成业务审核后的房东操作身份。 */
    private BusinessActor owner(BusinessActor user) { return new BusinessActor(user.userId(),Set.of("ROLE_OWNER")); }

    /** 返回只引用本用例材料的完整整租输入。 */
    private CatalogContracts.Write content() {
        return new CatalogContracts.Write(CatalogContracts.RentalMode.WHOLE,"测试好房仅供验证","测试城","测试区","测试小区","测试街1号（虚构）","虚构房源说明",proof,List.of(photo),
                List.of(new CatalogContracts.UnitInput("WHOLE","整套",new BigDecimal("60.50"),300000)));
    }

    /** 检查业务错误的HTTP语义，避免把其他故障误记成用例通过。 */
    private void status(int expected,org.assertj.core.api.ThrowableAssert.ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(expected));
    }

    /** 数据库测试配置，注册真实Mapper、事务和业务服务，以隔离密钥处理虚构身份。无组件扫描及Web服务器。 */
    @org.springframework.boot.test.context.TestConfiguration @EnableTransactionManagement
    @Import({OwnerApplicationService.class,ReviewAuditService.class,PropertyService.class,FileReferenceValidator.class,
            PropertyDirectCacheTestConfig.class})
    static class Config {
        /** 在随机独立库安装完整正式结构，避免回归写入业务库。 */
        @Bean(destroyMethod="close") com.enjoyrent.wallet.WalletTestDatabase database() throws Exception {
            return new com.enjoyrent.wallet.WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","migrate_owner_housing_application.sql","migrate_owner_housing_application.sql","create_promotion_tables.sql","create_booking_tables.sql","extend_wallet_for_rewards.sql","create_support_tables.sql","create_contract_rent_tables.sql","create_property_post_tables.sql");
        }
        /** 连接池由隔离库对象在测试上下文关闭时统一释放。 */
        @Bean(destroyMethod="") HikariDataSource source(com.enjoyrent.wallet.WalletTestDatabase database){return database.source();}

        /** 注册本模块全部真实MyBatis映射，保留数据库约束和行锁语义。 */
        @Bean
        SqlSessionFactory factory(DataSource source) throws Exception {
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);var config=new MybatisConfiguration();
            for(Class<?> mapper:List.of(OwnerApplicationMapper.class,HousingApplicationMapper.class,VerifiedOwnerMapper.class,ReviewEventMapper.class,FileObjectMapper.class,PropertyMapper.class,PropertyRevisionMapper.class,RentalUnitMapper.class))config.addMapper(mapper);
            factory.setConfiguration(config);return factory.getObject();
        }
        /** 创建房东申请映射代理。 */
        @Bean OwnerApplicationMapper applications(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(OwnerApplicationMapper.class);}
        /** 创建产权认证映射代理。 */
        @Bean HousingApplicationMapper housing(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(HousingApplicationMapper.class);}
        /** 创建核实身份映射代理。 */
        @Bean VerifiedOwnerMapper identities(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(VerifiedOwnerMapper.class);}
        /** 创建审核事件映射代理。 */
        @Bean ReviewEventMapper events(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(ReviewEventMapper.class);}
        /** 创建文件元数据映射代理。 */
        @Bean FileObjectMapper files(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(FileObjectMapper.class);}
        /** 创建房源映射代理。 */
        @Bean PropertyMapper properties(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(PropertyMapper.class);}
        /** 创建房源内容版本映射代理。 */
        @Bean PropertyRevisionMapper revisions(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(PropertyRevisionMapper.class);}
        /** 创建出租对象映射代理。 */
        @Bean RentalUnitMapper units(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(RentalUnitMapper.class);}
        /** 创建事务管理器，不包含HTTP生命周期。 */
        @Bean PlatformTransactionManager transactions(DataSource source){return new DataSourceTransactionManager(source);}
        /** 创建用于版本快照的JSON组件。 */
        @Bean ObjectMapper json(){return JsonMapper.builder().build();}
        /** 创建独立临时身份摘要密钥，不读取或覆盖开发与生产密钥。 */
        @Bean OwnerIdentityHasher hasher() throws Exception {
            Path file=Files.createTempFile("owner-test-key-",".bin");Files.write(file,new byte[32]);file.toFile().deleteOnExit();return new OwnerIdentityHasher(file.toString());
        }
    }
}
