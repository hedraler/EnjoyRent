package com.enjoyrent.support.profile;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.*;
import com.enjoyrent.support.share.PostShareService;
import com.enjoyrent.wallet.WalletTestDatabase;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 主页隐私、点赞分页、双向直接私信和旧约束迁移测试，仅使用随机独立MySQL库并在结束后清理。 */
@SpringJUnitConfig(UserHomePersistenceIT.Config.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class UserHomePersistenceIT {
    @Autowired UserHomeService home;
    @Autowired SupportService support;
    @Autowired PostShareService shares;
    @Autowired JdbcTemplate jdbc;
    private BusinessActor owner,reader,other;
    private long visible,hidden;
    /** 建立最小虚构账号及公开和隐藏帖子。 */
    @BeforeEach void setup(){owner=user();reader=user();other=user();visible=post(owner,"PUBLIC");hidden=post(owner,"HIDDEN");}
    /** 公开主页统计真实关注并排除停用账号，隐藏帖子只在本人接口显示。 */
    @Test void profilesAndOwnPostsRespectVisibility(){
        jdbc.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,'我的小家','记录生活')",owner.userId());
        jdbc.update("INSERT INTO user_follow(follower_user_id,followed_user_id) VALUES(?,?),(?,?),(?,?)",owner.userId(),reader.userId(),reader.userId(),owner.userId(),other.userId(),owner.userId());
        assertThat(home.home(owner.userId()).followingCount()).isEqualTo(1);assertThat(home.home(owner.userId()).followerCount()).isEqualTo(2);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",other.userId());assertThat(home.home(owner.userId()).followerCount()).isEqualTo(1);
        assertThat(home.posts(owner.userId(),null,1,15).items()).extracting(UserHomeContracts.HomePost::id).containsExactly(visible);
        assertThat(home.mine(owner,1,15).items()).extracting(UserHomeContracts.HomePost::id).containsExactly(hidden,visible);
        assertThat(home.mine(reader,1,15).total()).isZero();status(404,()->home.home(other.userId()));
    }
    /** 点赞历史限定本人，按点赞时间分页，公开状态和启用作者用于列表与总数。 */
    @Test void likedPostsArePrivateFilteredAndPaginated(){
        long second=post(other,"PUBLIC");
        jdbc.update("INSERT INTO community_post_like(post_id,user_id,created_at) VALUES(?,?,UTC_TIMESTAMP(3)-INTERVAL 1 DAY),(?,?,UTC_TIMESTAMP(3)),(?,?,UTC_TIMESTAMP(3))",visible,reader.userId(),second,reader.userId(),hidden,reader.userId());
        assertThat(home.liked(reader,1,1).items().getFirst().id()).isEqualTo(second);assertThat(home.liked(reader,1,1).total()).isEqualTo(2);
        assertThat(home.liked(reader,2,1).items().getFirst().id()).isEqualTo(visible);assertThat(home.liked(owner,1,15).items()).isEmpty();
        assertThat(home.posts(owner.userId(),reader.userId(),1,15).items().getFirst().liked()).isTrue();assertThat(home.posts(owner.userId(),null,1,15).items().getFirst().liked()).isFalse();
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",other.userId());assertThat(home.liked(reader,1,15).total()).isEqualTo(1);
        jdbc.update("UPDATE community_post SET status='HIDDEN' WHERE id=?",visible);assertThat(home.liked(reader,1,15).total()).isZero();status(400,()->home.liked(reader,0,15));
    }
    /** 无需目标发帖即可打开主页私信，两个方向复用一条会话，空会话不算最近聊天。 */
    @Test void directConversationIsCanonicalAndParticipantScoped(){
        var first=support.contact(new SupportContracts.Contact("USER",other.userId()),reader);
        var second=support.contact(new SupportContracts.Contact("USER",reader.userId()),other);
        assertThat(second.id()).isEqualTo(first.id());assertThat(first.contextType()).isEqualTo("USER");assertThat(first.contextId()).isZero();
        assertThat(shares.recipients(reader,"",1,11).total()).isZero();assertThat(support.conversationDetail(first.id(),reader).otherUserId()).isEqualTo(other.userId());
        status(404,()->support.conversationDetail(first.id(),owner));status(400,()->support.contact(new SupportContracts.Contact("USER",reader.userId()),reader));
        support.send(first.id(),new SupportContracts.Send("真实独立测试消息",UUID.randomUUID()),reader);
        assertThat(shares.recipients(reader,"",1,11).total()).isEqualTo(1);assertThat(support.messages(first.id(),other,1,20).total()).isEqualTo(1);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",other.userId());status(404,()->support.contact(new SupportContracts.Contact("USER",other.userId()),reader));
    }
    /** 创建无真实个人资料的测试账号。 */
    private BusinessActor user(){String name="home_"+UUID.randomUUID().toString().substring(0,20);jdbc.update("INSERT INTO app_user(username,password_hash) VALUES(?,'not-real')",name);return new BusinessActor(jdbc.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,name),Set.of("ROLE_TENANT"));}
    /** 插入指定可见性的普通文字帖子。 */
    private long post(BusinessActor actor,String status){String title="主页测试"+UUID.randomUUID();jdbc.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,status) VALUES(?,?,'文字内容','[]',?)",actor.userId(),title,status);return jdbc.queryForObject("SELECT id FROM community_post WHERE title=?",Long.class,title);}
    /** 验证明确业务拒绝，不将SQL异常当作权限通过。 */
    private void status(int code,Runnable action){assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(code));}
    /** 仅加载隔离数据源、事务和本轮查询及消息服务。 */
    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement
    static class Config {
        /** 将正式结构装入随机测试库，不启动HTTP、Redis或MQ。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","create_promotion_tables.sql","create_discovery_tables.sql","create_booking_tables.sql","extend_wallet_for_rewards.sql","create_support_tables.sql","create_property_post_tables.sql","create_social_notification_tables.sql","create_post_comment_tables.sql","create_post_share_tables.sql");}
        /** 数据源统一由随机库关闭。 */
        @Bean(destroyMethod="") DataSource source(WalletTestDatabase db){return db.source();}
        /** 复用真实参数化SQL。 */
        @Bean JdbcTemplate jdbc(DataSource source){return new JdbcTemplate(source);}
        /** 提供领域存储。 */
        @Bean BusinessStore store(JdbcTemplate jdbc){return new BusinessStore(jdbc);}
        /** 注册JSON处理器。 */
        @Bean ObjectMapper json(){return new ObjectMapper();}
        /** 注册正式主页查询。 */
        @Bean UserHomeService home(BusinessStore store,ObjectMapper json){return new UserHomeService(store,json);}
        /** 注册真实消息事务，其他未调用依赖使用替身。 */
        @Bean SupportService support(BusinessStore store,ObjectMapper json,ApplicationEventPublisher events){return new SupportService(store,mock(PromotionService.class),mock(BookingService.class),mock(LeaseService.class),mock(FileReferenceValidator.class),json,events);}
        /** 复用真实最近聊天筛选。 */
        @Bean PostShareService shares(BusinessStore store,ObjectMapper json,ApplicationEventPublisher events){return new PostShareService(store,json,events);}
        /** 同一数据源统一管理事务。 */
        @Bean PlatformTransactionManager transactions(DataSource source){return new DataSourceTransactionManager(source);}
    }
}
