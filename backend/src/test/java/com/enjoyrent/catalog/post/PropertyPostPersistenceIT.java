package com.enjoyrent.catalog.post;

import com.enjoyrent.catalog.post.PropertyPostContracts.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.WalletTestDatabase;
import com.enjoyrent.support.social.SocialService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 房源帖子的真实SQL与事务测试，使用随机独立MySQL库和虚构记录，关闭上下文后删除测试库。全程不启动HTTP后端，不写入enjoy_rent业务库。 */
@SpringJUnitConfig(PropertyPostPersistenceIT.Config.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class PropertyPostPersistenceIT {
    @Autowired PropertyPostService service;
    @Autowired SocialService notifications;
    @Autowired JdbcTemplate jdbc;
    private long propertyId;
    private BusinessActor owner, tenant, other;

    /** 为每个用例创建独立虚构账号、公开昵称和已上架房源，不读取真实产权材料。 */
    @BeforeEach void setup() {
        owner = user(); tenant = user(); other = user();
        jdbc.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,?,'喜欢采光好的家')", owner.userId(), "窗边的房东");
        String hash = UUID.randomUUID().toString().replace("-", "").repeat(2);
        jdbc.update("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'不应公开的测试实名')", hash);
        long verified = jdbc.queryForObject("SELECT id FROM verified_owner WHERE identity_hash=?", Long.class, hash);
        jdbc.update("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'WHOLE',?,'APPROVED',TRUE)", owner.userId(), verified, hash);
        propertyId = jdbc.queryForObject("SELECT id FROM rental_property WHERE owner_user_id=?", Long.class, owner.userId());
        jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)", propertyId,
                "{\"input\":{\"title\":\"窗边的家\",\"photoFileIds\":[123],\"address\":\"不应公开的地址\"}}");
    }

    /** 并发重复点赞和收藏均只有一条关系，取消操作重复执行也不会产生负计数。 */
    @Test void reactionsAreIdempotentUnderConcurrency() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) tasks.add(pool.submit(() -> service.react(propertyId, false, true, tenant)));
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        service.react(propertyId, true, true, tenant);
        service.react(propertyId, true, true, tenant);
        var social = service.social(propertyId, tenant.userId());
        assertThat(social.likeCount()).isEqualTo(1);
        assertThat(social.favoriteCount()).isEqualTo(1);
        assertThat(social.liked()).isTrue();
        assertThat(service.social(propertyId, other.userId()).liked()).isFalse();
        assertThat(service.social(propertyId, null).owner().displayName()).isEqualTo("窗边的房东");
        service.react(propertyId, false, false, tenant);
        service.react(propertyId, false, false, tenant);
        assertThat(service.social(propertyId, null).likeCount()).isZero();
    }

    /** 同一UUID并发提交返回同一条评论，改动正文复用标识会产生409冲突。 */
    @Test void commentRetryPreservesOriginal() throws Exception {
        var input = new WriteComment(" 这个房间采光怎么样？ ", UUID.randomUUID());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> service.addComment(propertyId, input, tenant));
            var second = pool.submit(() -> service.addComment(propertyId, input, tenant));
            assertThat(first.get(10, TimeUnit.SECONDS).id()).isEqualTo(second.get(10, TimeUnit.SECONDS).id());
        }
        var page = service.comments(propertyId, 1, 20);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items().getFirst().body()).isEqualTo("这个房间采光怎么样？");
        assertThat(page.items().getFirst().author().userId()).isEqualTo(tenant.userId());
        assertThatThrownBy(() -> service.addComment(propertyId, new WriteComment("修改后的文字", input.requestId()), tenant))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    /** 普通账号不能删除他人评论，作者删除后重试发布不能复活同一评论。 */
    @Test void deletionChecksOwnershipAndDoesNotResurrect() {
        var input = new WriteComment("周末可以看房吗？", UUID.randomUUID());
        var comment = service.addComment(propertyId, input, tenant);
        assertThatThrownBy(() -> service.deleteComment(propertyId, comment.id(), other))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        service.deleteComment(propertyId, comment.id(), tenant);
        service.deleteComment(propertyId, comment.id(), tenant);
        assertThat(service.comments(propertyId, 1, 20).total()).isZero();
        assertThatThrownBy(() -> service.addComment(propertyId, input, tenant))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    /** 房源下架后读写互动均返回404，分页越界和空白评论不能进入存储。 */
    @Test void hiddenPropertiesAndInvalidInputAreRejected() {
        assertThatThrownBy(() -> service.comments(propertyId, 0, 20)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.addComment(propertyId, new WriteComment(" ", UUID.randomUUID()), tenant))
                .isInstanceOf(ResponseStatusException.class);
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?", propertyId);
        assertThatThrownBy(() -> service.social(propertyId, null)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.react(propertyId, false, true, tenant)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.comments(propertyId, 1, 20)).isInstanceOf(ResponseStatusException.class);
    }

    /** 互动与通知同步持久化，重复请求不重复通知，取消互动不删除历史，本人操作不通知本人。 */
    @Test void reactionsNotifyOnlyOnceAndNeverNotifySelf() {
        service.react(propertyId, false, true, tenant);
        service.react(propertyId, false, true, tenant);
        service.react(propertyId, true, true, tenant);
        service.react(propertyId, false, true, owner);
        service.react(propertyId, false, false, tenant);
        var inbox = notifications.activities("reactions", owner, 1, 20);
        assertThat(inbox.total()).isEqualTo(2);
        assertThat(inbox.items()).extracting(item -> item.kind()).containsExactly("FAVORITE", "LIKE");
        assertThat(inbox.items().getFirst().photoFileId()).isEqualTo(123);
        assertThat(notifications.activities("reactions", other, 1, 20).total()).isZero();
    }

    /** 回复绑定同一房源的父评论并通知原作者，评论删除与房源下架后不再泄露旧正文或首图。 */
    @Test void repliesNotifyOriginalAuthorAndRespectDeletedContent() {
        var original = service.addComment(propertyId, new WriteComment("周末能看房吗", UUID.randomUUID()), tenant);
        var input = new WriteComment("可以，欢迎提前预约", UUID.randomUUID(), original.id());
        var reply = service.addComment(propertyId, input, owner);
        assertThat(service.addComment(propertyId, input, owner).id()).isEqualTo(reply.id());
        var received = notifications.activities("comments", tenant, 1, 20);
        assertThat(received.total()).isEqualTo(1);
        assertThat(received.items().getFirst().reply()).isTrue();
        assertThat(received.items().getFirst().body()).isEqualTo(input.body());
        assertThat(service.comments(propertyId, 1, 20).items().getLast().replyToCommentId()).isEqualTo(original.id());
        assertThatThrownBy(() -> service.addComment(propertyId, new WriteComment(input.body(), input.requestId()), owner))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> service.addComment(propertyId, new WriteComment("无效回复", UUID.randomUUID(), Long.MAX_VALUE), owner))
                .isInstanceOf(ResponseStatusException.class);
        service.deleteComment(propertyId, reply.id(), owner);
        var deleted = notifications.activities("comments", tenant, 1, 20).items().getFirst();
        assertThat(deleted.commentDeleted()).isTrue();
        assertThat(deleted.body()).isNull();
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?", propertyId);
        var hidden = notifications.activities("comments", owner, 1, 20).items().getFirst();
        assertThat(hidden.propertyAvailable()).isFalse();
        assertThat(hidden.propertyTitle()).isNull();
        assertThat(hidden.photoFileId()).isNull();
        assertThat(hidden.body()).isNull();
    }

    /** 关注通知保留历史，但回关和互关必须使用当前双向关系，取消后查询不沿用旧通知状态。 */
    @Test void historicalFollowNotificationUsesCurrentRelationships() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) tasks.add(pool.submit(() -> notifications.follow(owner.userId(), true, tenant)));
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        var initial = notifications.activities("follows", owner, 1, 20);
        assertThat(initial.total()).isEqualTo(1);
        assertThat(initial.items().getFirst().relationship().following()).isFalse();
        assertThat(initial.items().getFirst().relationship().followsMe()).isTrue();
        notifications.follow(tenant.userId(), true, owner);
        var mutual = notifications.activities("follows", owner, 1, 20).items().getFirst().relationship();
        assertThat(mutual.following()).isTrue();
        assertThat(mutual.followsMe()).isTrue();
        notifications.follow(owner.userId(), false, tenant);
        var oneWay = notifications.relationship(tenant.userId(), owner);
        assertThat(oneWay.following()).isTrue();
        assertThat(oneWay.followsMe()).isFalse();
        notifications.follow(tenant.userId(), false, owner);
        var historical = notifications.activities("follows", owner, 1, 20);
        assertThat(historical.total()).isEqualTo(1);
        assertThat(historical.items().getFirst().relationship().following()).isFalse();
        assertThat(historical.items().getFirst().relationship().followsMe()).isFalse();
        assertThatThrownBy(() -> notifications.follow(owner.userId(), true, owner)).isInstanceOf(ResponseStatusException.class);
    }

    /** 只能标记本人通知已读，重复操作幂等，非法分类和无界分页被拒绝。 */
    @Test void notificationReadIsPrivateAndIdempotent() {
        notifications.follow(owner.userId(), true, tenant);
        long id = notifications.activities("follows", owner, 1, 20).items().getFirst().id();
        assertThatThrownBy(() -> notifications.read(id, other)).isInstanceOf(ResponseStatusException.class);
        notifications.read(id, owner);
        notifications.read(id, owner);
        assertThat(notifications.activities("follows", owner, 1, 20).items().getFirst().readAt()).isNotNull();
        assertThatThrownBy(() -> notifications.activities("all OR 1=1", owner, 1, 20)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> notifications.activities("comments", owner, 1, 1000)).isInstanceOf(ResponseStatusException.class);
    }

    /** 插入无现实含义的测试账号并取得稳定的数据库主键。 */
    private BusinessActor user() {
        String username = "modal_" + UUID.randomUUID().toString().substring(0, 20);
        jdbc.update("INSERT INTO app_user(username,password_hash) VALUES(?,'not-a-real-password')", username);
        return new BusinessActor(jdbc.queryForObject("SELECT id FROM app_user WHERE username=?", Long.class, username), Set.of("ROLE_TENANT"));
    }

    /** 独立数据库与事务配置，不加载Web、MQ、定时任务或完整应用。 */
    @Configuration(proxyBeanMethods=false)
    @EnableTransactionManagement
    static class Config {
        /** 在随机测试库装入正式依赖结构与本次互动增量。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase("create_file_object_table.sql", "create_owner_catalog_tables.sql", "create_promotion_tables.sql","create_discovery_tables.sql",
                    "create_booking_tables.sql", "extend_wallet_for_rewards.sql", "create_support_tables.sql", "create_property_post_tables.sql", "create_social_notification_tables.sql");
        }
        /** 复用由隔离数据库对象统一关闭的连接池。 */
        @Bean(destroyMethod="") DataSource source(WalletTestDatabase database) { return database.source(); }
        /** 为正式SQL提供参数绑定和查询。 */
        @Bean JdbcTemplate jdbc(DataSource source) { return new JdbcTemplate(source); }
        /** 提供受事务代理保护的正式SQL存储组件。 */
        @Bean BusinessStore store(JdbcTemplate jdbc) { return new BusinessStore(jdbc); }
        /** 注册真实互动服务，保留行锁与幂等约束。 */
        @Bean PropertyPostService service(BusinessStore store, SocialService notifications) { return new PropertyPostService(store, notifications); }
        /** 注册真实互动通知服务，与评论共用事务存储。 */
        @Bean SocialService notifications(BusinessStore store) { return new SocialService(store); }
        /** 提供本机独立数据库事务管理器。 */
        @Bean PlatformTransactionManager transactions(DataSource source) { return new DataSourceTransactionManager(source); }
    }
}
