package com.enjoyrent.catalog;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.catalog.dto.CatalogContracts;
import com.enjoyrent.catalog.mapper.*;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.owner.dto.OwnerContracts;
import com.enjoyrent.owner.mapper.*;
import com.enjoyrent.owner.service.*;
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

/** 房东认证及房源的真实数据库集成测试，验证身份复用、审核原子性、并发、版本与访问边界。只加载数据和事务组件，使用随机测试数据，不启动HTTP后端。 */
@SpringJUnitConfig(OwnerCatalogPersistenceIT.Config.class)
class OwnerCatalogPersistenceIT {
    @Autowired OwnerApplicationService owners;
    @Autowired PropertyService properties;
    @Autowired FileObjectMapper files;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    private JdbcTemplate jdbc;
    private final List<Long> users = new ArrayList<>();
    private BusinessActor applicant, other, admin;
    private long identityFile, otherIdentity, proof, photo;

    /** 创建隔离账号和虚构文件记录，不读取真实身份材料或开发密钥。 */
    @BeforeEach
    void setup() {
        jdbc = new JdbcTemplate(dataSource);
        applicant = user("TENANT"); other = user("TENANT"); admin = user("ADMIN");
        identityFile = file(applicant.userId(), FilePurpose.OWNER_IDENTITY);
        otherIdentity = file(other.userId(), FilePurpose.OWNER_IDENTITY);
        proof = file(applicant.userId(), FilePurpose.PROPERTY_OWNERSHIP);
        photo = file(applicant.userId(), FilePurpose.PUBLIC_IMAGE);
    }

    /** 只删除本用例随机账号关联的记录，按外键依赖顺序清理，不清空业务表。 */
    @AfterEach
    void cleanup() {
        List<Long> identities = new ArrayList<>();
        for (long user : users) {
            identities.addAll(jdbc.queryForList("SELECT verified_owner_id FROM owner_profile WHERE user_id=?", Long.class, user));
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
        status(400,()->owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(otherIdentity)),applicant));
        var application = owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant);
        status(409,()->owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant));
        status(403,()->owners.review(application.id(),new OwnerContracts.Review(true,"核验通过",number()),applicant));
        status(403,()->owners.review(application.id(),new OwnerContracts.Review(true,"核验通过",number()),new BusinessActor(applicant.userId(),Set.of("ROLE_ADMIN"))));
        var approved = owners.review(application.id(),new OwnerContracts.Review(true,"虚构材料验证",number()),admin);
        assertThat(approved.status()).isEqualTo("APPROVED"); assertThat(approved.history()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='OWNER'",Integer.class,applicant.userId())).isEqualTo(1);
        status(409,()->owners.review(application.id(),new OwnerContracts.Review(false,"重复",null),admin));
        status(409,()->owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant));
    }

    /** 验证拒绝后可重新申请，同一已核实证件在不同账号上复用稳定产权人ID。 */
    @Test
    void rejectionAllowsResubmissionAndIdentityIsSharedAcrossAccounts() {
        var first = owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant);
        owners.review(first.id(),new OwnerContracts.Review(false,"材料需补充",null),admin);
        long verified = approve(applicant, identityFile);
        long shared = approve(other, otherIdentity);
        assertThat(shared).isEqualTo(verified);
        assertThat(owners.mine(applicant,1,10).total()).isEqualTo(2);
    }

    /** 验证账号身份、OWNER角色与审核历史随外层事务共同回滚，没有部分授予。 */
    @Test
    void approvalRollsBackIdentityRoleAndAuditTogether() {
        var application=owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant);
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
        var application=owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(identityFile)),applicant);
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

    /** 同一核实产权人的其他账号不能把同一地址重复创建为另一套住房或另一种出租方式。 */
    @Test
    void sameVerifiedOwnerCannotDuplicatePhysicalAddressAcrossAccounts() {
        approve(applicant,identityFile);approve(other,otherIdentity);properties.create(content(),owner(applicant));
        long otherProof=file(other.userId(),FilePurpose.PROPERTY_OWNERSHIP),otherPhoto=file(other.userId(),FilePurpose.PUBLIC_IMAGE);
        var base=content();var duplicate=new CatalogContracts.Write(CatalogContracts.RentalMode.ROOM,base.title(),base.city(),base.district(),base.community(),base.address(),base.description(),otherProof,List.of(otherPhoto),
                List.of(new CatalogContracts.UnitInput("R1","房间",BigDecimal.TEN,100000)));
        assertThatThrownBy(()->properties.create(duplicate,owner(other))).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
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
        var application=owners.submit(new OwnerContracts.Submit("虚构测试姓名",List.of(file)),user);
        return owners.review(application.id(),new OwnerContracts.Review(true,"虚构资料核验",number()),admin).verifiedOwnerId();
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
    @Configuration @EnableTransactionManagement
    @Import({OwnerApplicationService.class,ReviewAuditService.class,PropertyService.class,FileReferenceValidator.class})
    static class Config {
        /** 从本地变量创建有界连接池，仅用于显式数据库集成测试。 */
        @Bean(destroyMethod="close")
        HikariDataSource source() throws Exception {
            Map<String,String> env=new HashMap<>();Path file=Files.exists(Path.of(".env"))?Path.of(".env"):Path.of("../.env");
            if(Files.exists(file))for(String line:Files.readAllLines(file)){
                String text=line.trim();int split=text.indexOf('=');if(split<1||text.startsWith("#"))continue;
                String key=text.substring(0,split).trim();if(!Set.of("MYSQL_DATABASE","MYSQL_USER","MYSQL_PASSWORD").contains(key))continue;
                String value=text.substring(split+1).trim();if(value.length()>=2&&((value.startsWith("\"")&&value.endsWith("\""))||(value.startsWith("'")&&value.endsWith("'"))))value=value.substring(1,value.length()-1);env.put(key,value);
            }
            for(String key:Set.of("MYSQL_DATABASE","MYSQL_USER","MYSQL_PASSWORD"))if(System.getenv(key)!=null)env.put(key,System.getenv(key));
            String database=env.getOrDefault("MYSQL_DATABASE","enjoy_rent");if(!database.matches("[a-zA-Z0-9_]+"))throw new IllegalArgumentException("数据库名不合法");
            HikariConfig config=new HikariConfig();config.setJdbcUrl("jdbc:mysql://127.0.0.1:13306/"+database+"?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
            config.setUsername(env.getOrDefault("MYSQL_USER","enjoy_rent_app"));config.setPassword(env.get("MYSQL_PASSWORD"));config.setMaximumPoolSize(5);config.setConnectionTimeout(3000);return new HikariDataSource(config);
        }

        /** 注册本模块全部真实MyBatis映射，保留数据库约束和行锁语义。 */
        @Bean
        SqlSessionFactory factory(DataSource source) throws Exception {
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);var config=new MybatisConfiguration();
            for(Class<?> mapper:List.of(OwnerApplicationMapper.class,VerifiedOwnerMapper.class,ReviewEventMapper.class,FileObjectMapper.class,PropertyMapper.class,PropertyRevisionMapper.class,RentalUnitMapper.class))config.addMapper(mapper);
            factory.setConfiguration(config);return factory.getObject();
        }
        /** 创建房东申请映射代理。 */
        @Bean OwnerApplicationMapper applications(SqlSessionFactory f){return new SqlSessionTemplate(f).getMapper(OwnerApplicationMapper.class);}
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
