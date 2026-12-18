package com.enjoyrent.promotion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.PromotionMapperTestConfiguration;
import com.enjoyrent.promotion.dto.PostCommentContracts.*;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.wallet.QueryBudget;
import com.enjoyrent.wallet.WalletTestDatabase;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.concurrent.*;

import javax.sql.DataSource;

/** 评论、回复、点赞及公开主页的真实SQL事务测试。仅使用随机独立MySQL库和虚构账号，关闭后清理，不启动HTTP后端。 */
@SpringJUnitConfig(PostCommentPersistenceIT.Config.class)
@org.springframework.test.annotation.DirtiesContext(
        classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class PostCommentPersistenceIT {
    @Autowired PostCommentService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired CommunityPostService posts;
    @Autowired PlatformTransactionManager transactions;
    private BusinessActor author, reader, other;
    private long postId, otherPost;

    /** 每个用例建立独立虚构用户和公开帖子，不接触业务库。 */
    @BeforeEach
    void setup() {
        author = user();
        reader = user();
        other = user();
        postId = post(author.userId());
        otherPost = post(other.userId());
    }

    /** 同页混合普通帖和共享授权的推广帖，对照单篇详情，检验不同页长的实际查询次数与原有顺序。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 8})
    void publicListsBatchCardsAndPreserveDetail(int size) {
        String marker = UUID.randomUUID().toString();
        long cooperation = activeCooperation();
        jdbc.update("UPDATE community_post SET status='HIDDEN', title=? WHERE id=?", marker, postId);
        List<Post> expected = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            long id = post(author.userId());
            if (index % 2 == 0) {
                jdbc.update("UPDATE community_post SET body=? WHERE id=?", "正文命中" + marker, id);
                jdbc.update("INSERT INTO post_region(post_id, province, city, district) VALUES(?, '浙江省', '杭州市', ?)",
                        id, "地区" + index);
            } else {
                jdbc.update("UPDATE community_post SET title=?, cooperation_id=? WHERE id=?",
                        "标题命中" + marker, cooperation, id);
            }
            expected.addFirst(posts.detail(id));
        }
        assertThat(expected.getFirst().cardActive()).isTrue();
        assertThat(expected.getFirst().photoFileIds()).containsExactly(772L);
        var firstPage = expected.subList(0, size);
        Assertions.assertAll(
                () -> {
                    var page = QueryBudget.read(jdbc, transactions, 3, () -> posts.browse(marker, 1, size));
                    assertThat(page.total()).isEqualTo(8);
                    assertThat(page.items()).isEqualTo(firstPage);
                },
                () -> {
                    var page = QueryBudget.read(jdbc, transactions, 3, () -> posts.myPosts(author, 1, size));
                    assertThat(page.total()).isEqualTo(9);
                    assertThat(page.items()).isEqualTo(firstPage);
                },
                () -> {
                    var page = QueryBudget.read(jdbc, transactions, 4,
                            () -> service.posts(author.userId(), 1, size));
                    assertThat(page.total()).isEqualTo(8);
                    assertThat(page.items()).isEqualTo(firstPage);
                });
        assertThat(posts.myPosts(author, 2, 8).items()).containsExactly(posts.ownDetail(postId, author));
        assertThat(posts.browse(marker, 2, 3).items()).isEqualTo(expected.subList(3, 6));
        assertThat(service.posts(author.userId(), 2, 3).items()).isEqualTo(expected.subList(3, 6));
        status(404, () -> posts.detail(postId));
    }

    /** 普通帖、缺失地区的早期内容和空页不查推广资料，管理员身份不扩大本人列表，停用作者主页仍不可访问。 */
    @Test
    void publicListsScopeOrdinaryPostsAndEmptyPages() {
        String marker = "共同正文" + UUID.randomUUID();
        jdbc.update("UPDATE community_post SET body=? WHERE id IN (?,?)", marker, postId, otherPost);
        var own = posts.detail(postId);
        var foreign = posts.detail(otherPost);
        var elevated = new BusinessActor(author.userId(), Set.of("ROLE_TENANT", "ROLE_ADMIN"));
        var visible = QueryBudget.read(jdbc, transactions, 2, () -> posts.browse(marker, 1, 8));
        assertThat(visible.items()).containsExactly(foreign, own);
        assertThat(visible.total()).isEqualTo(2);
        var mine = QueryBudget.read(jdbc, transactions, 2, () -> posts.myPosts(elevated, 1, 8));
        assertThat(mine.items()).containsExactly(own);
        assertThat(mine.total()).isOne();
        var profile = QueryBudget.read(jdbc, transactions, 3, () -> service.posts(author.userId(), 1, 8));
        assertThat(profile.items()).containsExactly(own);
        assertThat(profile.total()).isOne();
        var empty = QueryBudget.read(jdbc, transactions, 2, () -> posts.browse(marker, 2, 8));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.total()).isEqualTo(2);
        status(400, () -> posts.browse("长".repeat(101), 1, 8));
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?", author.userId());
        status(404, () -> service.posts(author.userId(), 1, 8));
        status(400, () -> service.posts(author.userId(), 0, 8));
    }

    /** 在临时库准备可推广的单元、公开版本和授权，房源图片编号仅用于校验列表回退。 */
    private long activeCooperation() {
        String key = UUID.randomUUID().toString().replace("-", "") + "0".repeat(32);
        jdbc.update("INSERT INTO verified_owner(identity_hash, legal_name) VALUES(?, '测试产权人')", key);
        jdbc.update("""
                INSERT INTO rental_property(owner_user_id, verified_owner_id, rental_mode, address_key, status, published)
                SELECT ?, id, 'ROOM', ?, 'APPROVED', TRUE FROM verified_owner WHERE identity_hash=?
                """, other.userId(), key, key);
        jdbc.update("""
                INSERT INTO rental_unit(property_id, unit_code)
                SELECT id, 'ROOM_A' FROM rental_property WHERE address_key=?
                """, key);
        jdbc.update("""
                INSERT INTO property_revision(property_id, revision_number, snapshot_json)
                SELECT p.id, 1, JSON_OBJECT(
                    'input', JSON_OBJECT('title','公开房源','city','杭州市','photoFileIds',JSON_ARRAY(772)),
                    'units', JSON_ARRAY(JSON_OBJECT('id',u.id,'name','主卧','area',19.5,'monthlyRentFen',210000)))
                FROM rental_property p JOIN rental_unit u ON u.property_id=p.id WHERE p.address_key=?
                """, key);
        jdbc.update("""
                INSERT INTO cooperation(unit_id, owner_user_id, creator_user_id, arrival_fen, deal_fen,
                                        rules_version, expires_at, request_id, status, accepted_at)
                SELECT u.id, p.owner_user_id, ?, 2000, 0, ?, UTC_TIMESTAMP(3)+INTERVAL 5 DAY, ?, 'ACTIVE', UTC_TIMESTAMP(3)
                FROM rental_property p JOIN rental_unit u ON u.property_id=p.id WHERE p.address_key=?
                """, author.userId(), CooperationService.RULES, UUID.randomUUID().toString(), key);
        return jdbc.queryForObject("SELECT id FROM cooperation WHERE creator_user_id=?", Long.class, author.userId());
    }

    /** 同一UUID重试只保存一次，改正文或回复目标被拒绝；回复不能跨帖或指向删除内容。 */
    @Test
    void commentsAndRepliesAreScopedAndIdempotent() {
        UUID key = UUID.randomUUID();
        Comment first = service.write(postId, new WriteComment("第一条评论", key, null), reader);
        assertThat(service.write(postId, new WriteComment("第一条评论", key, null), reader).id())
                .isEqualTo(first.id());
        status(409, () -> service.write(postId, new WriteComment("改写正文", key, null), reader));
        Comment reply =
                service.write(
                        postId, new WriteComment("回复内容", UUID.randomUUID(), first.id()), author);
        assertThat(reply.replyToCommentId()).isEqualTo(first.id());
        assertThat(reply.replyToUsername()).isEqualTo(first.author().username());
        status(
                404,
                () ->
                        service.write(
                                otherPost,
                                new WriteComment("跨帖回复", UUID.randomUUID(), first.id()),
                                other));
        status(403, () -> service.delete(postId, first.id(), other));
        service.delete(postId, first.id(), reader);
        status(409, () -> service.write(postId, new WriteComment("第一条评论", key, null), reader));
        status(
                404,
                () ->
                        service.write(
                                postId,
                                new WriteComment("已删除目标", UUID.randomUUID(), first.id()),
                                author));
        var visible = service.comments(postId, null, 1, 20);
        assertThat(visible.total()).isEqualTo(1);
        assertThat(visible.items().getFirst().replyToUsername()).isNull();
    }

    /** 隐藏持有帖子锁时，并发评论必须等待提交并依据隐藏后的状态拒绝写入。 */
    @Test
    void hidingSerializesWithCommentWrites() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var transaction =
                    new org.springframework.transaction.support.TransactionTemplate(transactions);
            Future<Integer> result =
                    transaction.execute(
                            state -> {
                                jdbc.queryForObject(
                                        "SELECT id FROM community_post WHERE id=? FOR UPDATE",
                                        Long.class,
                                        postId);
                                Future<Integer> comment =
                                        pool.submit(
                                                () -> {
                                                    started.countDown();
                                                    try {
                                                        service.write(
                                                                postId,
                                                                new WriteComment(
                                                                        "并发评论",
                                                                        UUID.randomUUID(),
                                                                        null),
                                                                reader);
                                                        return 200;
                                                    } catch (ResponseStatusException exception) {
                                                        return exception.getStatusCode().value();
                                                    }
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException exception) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(exception);
                                }
                                posts.hide(
                                        postId,
                                        new com.enjoyrent.promotion.dto.PromotionContracts.Hide(
                                                0, "作者下架帖子"),
                                        author);
                                return comment;
                            });
            assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(404);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM community_post_comment WHERE post_id=?",
                                    Long.class,
                                    postId))
                    .isZero();
        }
    }

    /** 并发重复点赞只建立一次关系，匿名与其他账号的点赞状态保持隔离。 */
    @Test
    void likesAreIdempotentAndViewerScoped() throws Exception {
        long id =
                service.write(postId, new WriteComment("可以点赞", UUID.randomUUID(), null), author)
                        .id();
        try (var pool = Executors.newFixedThreadPool(5)) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 12; i++)
                tasks.add(pool.submit(() -> service.like(postId, id, true, reader)));
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        assertThat(service.comments(postId, reader.userId(), 1, 20).items().getFirst().liked())
                .isTrue();
        assertThat(service.comments(postId, null, 1, 20).items().getFirst().liked()).isFalse();
        assertThat(service.comments(postId, other.userId(), 1, 20).items().getFirst().likeCount())
                .isEqualTo(1);
        service.like(postId, id, false, reader);
        assertThat(service.like(postId, id, false, reader).likeCount()).isZero();
        status(404, () -> service.like(otherPost, id, true, reader));
        service.delete(postId, id, author);
        status(404, () -> service.like(postId, id, true, reader));
    }

    /** 隐藏帖子停止评论读取与写入；公开主页只展示公开帖子和最小资料，禁用账号不可读取。 */
    @Test
    void hiddenContentAndPublicProfilesRespectVisibility() {
        service.write(postId, new WriteComment("公开内容", UUID.randomUUID(), null), reader);
        assertThat(service.profile(author.userId()).username()).startsWith("comment_");
        assertThat(service.posts(author.userId(), 1, 12).total()).isEqualTo(1);
        jdbc.update("UPDATE community_post SET status='HIDDEN' WHERE id=?", postId);
        assertThat(service.posts(author.userId(), 1, 12).items()).isEmpty();
        status(404, () -> service.comments(postId, null, 1, 20));
        status(
                404,
                () ->
                        service.write(
                                postId,
                                new WriteComment("下架后评论", UUID.randomUUID(), null),
                                reader));
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?", author.userId());
        status(404, () -> service.profile(author.userId()));
        status(400, () -> service.comments(otherPost, null, 0, 100));
    }

    /** 创建无现实含义的测试用户，只设置最小可用字段。 */
    private BusinessActor user() {
        String name = "comment_" + UUID.randomUUID().toString().substring(0, 20);
        jdbc.update("INSERT INTO app_user(username,password_hash) VALUES(?,'not-real')", name);
        return new BusinessActor(
                jdbc.queryForObject("SELECT id FROM app_user WHERE username=?", Long.class, name),
                Set.of("ROLE_TENANT"));
    }

    /** 创建普通公开测试帖子，不包含私有材料或真实地址。 */
    private long post(long userId) {
        String title = "测试帖子" + UUID.randomUUID();
        jdbc.update(
                "INSERT INTO community_post(author_user_id,title,body,photo_ids_json)"
                    + " VALUES(?,?,'公开测试内容','[]')",
                userId,
                title);
        return jdbc.queryForObject(
                "SELECT id FROM community_post WHERE title=?", Long.class, title);
    }

    /** 核对服务显式拒绝时的HTTP状态，不将数据库异常当成权限通过。 */
    private void status(int expected, Runnable work) {
        assertThatThrownBy(work::run)
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(expected));
    }

    /** 测试仅加载SQL存储、事务和必要领域服务，不加载Web服务器及定时任务。 */
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({
        PromotionMapperTestConfiguration.class,
        PostCommentService.class,
        CommunityPostService.class,
        CooperationService.class,
        PromotionContextService.class,
        PromotionEventService.class
    })
    static class Config {
        /** 安装正式依赖结构及新增评论表到随机独立测试库。 */
        @Bean(destroyMethod = "close")
        WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase(
                    "create_file_object_table.sql",
                    "create_owner_catalog_tables.sql",
                    "create_promotion_tables.sql",
                    "create_discovery_tables.sql",
                    "create_booking_tables.sql",
                    "extend_wallet_for_rewards.sql",
                    "create_support_tables.sql",
                    "create_property_post_tables.sql",
                    "create_social_notification_tables.sql",
                    "create_post_comment_tables.sql");
        }

        /** 共用由测试库统一关闭的数据源。 */
        @Bean(destroyMethod = "")
        DataSource source(WalletTestDatabase database) {
            return database.source();
        }

        /** 为正式SQL提供参数化查询。 */
        @Bean
        JdbcTemplate jdbc(DataSource source) {
            return new JdbcTemplate(source);
        }

        /** 使用真实事务存储。 */
        @Bean
        BusinessStore store(JdbcTemplate jdbc) {
            return new BusinessStore(jdbc);
        }

        /** 为内容组装提供正式JSON实现。 */
        @Bean
        ObjectMapper json() {
            return new ObjectMapper();
        }

        /** 隔离本测试不调用的文件写入校验。 */
        @Bean
        FileReferenceValidator files() {
            return mock(FileReferenceValidator.class);
        }

        /** 提供独立库事务边界。 */
        @Bean
        PlatformTransactionManager transactions(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
    }
}
