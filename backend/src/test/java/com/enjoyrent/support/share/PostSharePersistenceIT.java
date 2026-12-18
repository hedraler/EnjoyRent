package com.enjoyrent.support.share;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.*;
import com.enjoyrent.support.share.PostShareContracts.*;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.promotion.service.PostCommentService;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.wallet.WalletTestDatabase;
import com.enjoyrent.wallet.QueryBudget;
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
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 分享批次、聊天卡片、收件人归属及帖子点赞的真实SQL测试。使用随机独立库，结束后删除测试库，不启动真实HTTP服务器或改写业务库。 */
@SpringJUnitConfig(PostSharePersistenceIT.Config.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class PostSharePersistenceIT {
    @Autowired PostShareService shares;
    @Autowired SupportService support;
    @Autowired PostCommentService posts;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    private BusinessActor sender,author,first,second,outsider;
    private long postId,one,two;
    /** 准备虚构公开帖子及两位有实际聊天记录的收件人。 */
    @BeforeEach void setup(){sender=user();author=user();first=user();second=user();outsider=user();postId=post(author.userId(),"[123,456]");one=conversation(sender,first,ChatScope.PERSONAL);seed(one,first);two=conversation(sender,second,ChatScope.PERSONAL);seed(two,second);}
    /** 同一用户的不同身份分别列出，未聊天及无关账号不可枚举。 */
    @Test void recipientsAreDistinctAndActuallyRecent(){
        long another=conversation(sender,first,ChatScope.OWNER);seed(another,first);
        conversation(sender,outsider,ChatScope.PERSONAL);long unrelated=conversation(author,outsider,ChatScope.PERSONAL);seed(unrelated,outsider);
        var result=shares.recipients(sender,"",1,11);assertThat(result.total()).isEqualTo(3);
        assertThat(result.items().getFirst().userId()).isEqualTo(first.userId());assertThat(result.items().getFirst().conversationId()).isEqualTo(another);
        String name=jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,second.userId());assertThat(shares.recipients(sender,name,1,11).total()).isEqualTo(1);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",second.userId());assertThat(shares.recipients(sender,"",1,11).total()).isEqualTo(2);
    }
    /** 多选发送为每人写入独立卡片和附言，重试和重排收件人不会重复发送。 */
    @Test void multiRecipientShareCreatesTwoSeparateMessagesAndIsIdempotent(){
        UUID key=UUID.randomUUID();var input=new Share(List.of(one,two,one),"  看看这个家  ",key);
        var result=shares.share(postId,input,sender);assertThat(result.recipients()).hasSize(2);
        for(var target:result.recipients()){
            assertThat(target.noteMessageId()).isGreaterThan(target.postMessageId());
            var messages=support.messages(target.conversationId(),sender,1,20).items();assertThat(messages).hasSize(3);
            var card=messages.stream().filter(m->m.kind().equals("POST_SHARE")).findFirst().orElseThrow();assertThat(card.sharedPost().photoFileId()).isEqualTo(123);
            assertThat(card.sharedPost().authorUserId()).isEqualTo(author.userId());assertThat(card.sharedPost().authorUsername()).startsWith("share_");
            assertThat(messages.stream().filter(m->m.id()==target.noteMessageId()).findFirst().orElseThrow().body()).isEqualTo("看看这个家");
        }
        var again=shares.share(postId,new Share(List.of(two,one),"看看这个家",key),sender);assertThat(again).isEqualTo(result);
        assertThat(support.messages(one,sender,1,20).total()).isEqualTo(3);
        status(409,()->shares.share(postId,new Share(List.of(one),"不同附言",key),sender));
        UUID messageKey=UUID.nameUUIDFromBytes((key+"|conversation|"+one+"|POST").getBytes(StandardCharsets.UTF_8));
        status(409,()->support.send(one,new SupportContracts.Send("分享了一个帖子",messageKey),sender));
    }
    /** 任一接收人无权发送时整批回滚，不能留下部分消息或分享批次。 */
    @Test void invalidRecipientsRollbackWholeBatch(){
        UUID key=UUID.randomUUID();status(404,()->shares.share(postId,new Share(List.of(one,Long.MAX_VALUE),"附言",key),sender));
        assertThat(support.messages(one,sender,1,20).total()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_share_request WHERE sender_user_id=?",Long.class,sender.userId())).isZero();
        status(400,()->shares.share(postId,new Share(List.of(-1L),"",UUID.randomUUID()),sender));
        status(404,()->support.messages(one,outsider,1,20));
    }
    /** 无图帖子使用受限文字摘要，隐藏后聊天不再返回历史内容，但原请求仍可安全核对。 */
    @Test void textOnlyAndHiddenCardsRespectCurrentVisibility(){
        jdbc.update("UPDATE community_post SET photo_ids_json='[]',body=? WHERE id=?","分享文字".repeat(150),postId);
        UUID key=UUID.randomUUID();var input=new Share(List.of(one),"",key);var sent=shares.share(postId,input,sender);
        assertThat(sent.recipients().getFirst().noteMessageId()).isNull();assertThat(support.messages(one,sender,1,20).total()).isEqualTo(2);
        var card=support.messages(one,sender,1,20).items().getFirst().sharedPost();assertThat(card.photoFileId()).isNull();assertThat(card.body().length()).isLessThanOrEqualTo(281);
        jdbc.update("UPDATE community_post SET status='HIDDEN' WHERE id=?",postId);
        var hidden=support.messages(one,first,1,20).items().getFirst().sharedPost();assertThat(hidden.available()).isFalse();assertThat(hidden.body()).isNull();assertThat(hidden.authorUsername()).isNull();
        assertThat(shares.share(postId,input,sender)).isEqualTo(sent);status(404,()->shares.share(postId,new Share(List.of(one),"",UUID.randomUUID()),sender));
    }
    /** 验证从房源会话分享帖子时，卡片和附言均不继承房源入口，重复分享返回原结果。 */
    @Test void sharesAndNotesDoNotBindToConversationEntryPoints() {
        jdbc.update("INSERT INTO conversation_context VALUES(?,'PROPERTY',72)",one);
        var request=new Share(List.of(one),"关于这套房",UUID.randomUUID());
        var result=shares.share(postId,request,sender);
        assertThat(shares.share(postId,request,sender)).isEqualTo(result);
        var history=support.messages(one,sender,1,10).items();
        assertThat(history.get(0).context()).isNull();
        assertThat(history.get(1).context()).isNull();
        assertThat(history.get(1).sharedPost().postId()).isEqualTo(postId);
    }

    /** 核对分页查询次数与跨节点推送内容，确保摘要截取保留完整表情，作者停用后隐藏卡片详情。 */
    @Test void messagePageAndCrossNodeDeliveryRespectDisabledAuthorsAndUnicode() {
        String excerpt="房".repeat(279)+"🏡";
        jdbc.update("UPDATE community_post SET body=? WHERE id=?",excerpt+"余下内容",postId);
        var sent=shares.share(postId,new Share(List.of(one),"",UUID.randomUUID()),sender);
        long cardId=sent.recipients().getFirst().postMessageId();
        for(int i=0;i<48;i++) seed(one,first);
        var page=QueryBudget.read(jdbc,transactions,3,()->support.messages(one,first,1,50));
        assertThat(page.total()).isEqualTo(50);
        assertThat(page.items()).hasSize(50).extracting(SupportContracts.Message::id).isSortedAccordingTo(Comparator.reverseOrder());
        var card=page.items().get(48);
        assertThat(card.id()).isEqualTo(cardId);
        assertThat(card.sharedPost().body()).isEqualTo(excerpt+"…");
        assertThat(support.pushEvent("MessageStored",one,cardId,0).message()).isEqualTo(card);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",author.userId());
        var hidden=QueryBudget.read(jdbc,transactions,3,()->support.messages(one,sender,1,50)).items().get(48);
        assertThat(hidden.sharedPost()).isEqualTo(new SupportContracts.SharedPost(postId,false,null,null,null,null,null));
        assertThat(support.pushEvent("MessageStored",one,cardId,0).message()).isEqualTo(hidden);
        assertThat(support.pushEvent("MessageStored",two,cardId,0)).isNull();
        status(404,()->shares.share(postId,new Share(List.of(one),"",UUID.randomUUID()),sender));
    }

    /** 帖子点赞为明确设置关系，重复请求不增加计数，当前账号状态相互隔离。 */
    @Test void postLikesArePersistentAndIdempotent(){
        assertThat(posts.react(postId,true,sender).likeCount()).isEqualTo(1);assertThat(posts.react(postId,true,sender).likeCount()).isEqualTo(1);
        assertThat(posts.social(postId,null).liked()).isFalse();assertThat(posts.social(postId,sender.userId()).liked()).isTrue();assertThat(posts.react(postId,false,sender).likeCount()).isZero();
    }
    /** 创建最小测试用户，名称不含真实身份信息。 */
    private BusinessActor user(){String name="share_"+UUID.randomUUID().toString().substring(0,20);jdbc.update("INSERT INTO app_user(username,password_hash) VALUES(?,'not-real')",name);return new BusinessActor(jdbc.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,name),Set.of("ROLE_TENANT"));}
    /** 创建可分享的公开普通帖子。 */
    private long post(long user,String photos){String title="测试分享"+UUID.randomUUID();jdbc.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json) VALUES(?,?,'文字摘要',?)",user,title,photos);return jdbc.queryForObject("SELECT id FROM community_post WHERE title=?",Long.class,title);}
    /** 建立指定上下文的已有会话，不能据此自动算作实际聊天。 */
    private long conversation(BusinessActor a,BusinessActor b,ChatScope peerScope) {
        boolean firstLow=a.userId()<b.userId();
        long low=Math.min(a.userId(),b.userId()),high=Math.max(a.userId(),b.userId());
        String ls=firstLow?"PERSONAL":peerScope.name(), hs=firstLow?peerScope.name():"PERSONAL";
        jdbc.update("INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,?,?,?)",low,ls,high,hs);
        return jdbc.queryForObject("SELECT id FROM conversation WHERE user_low=? AND low_scope=? AND user_high=? AND high_scope=?",Long.class,low,ls,high,hs);
    }
    /** 插入一条虚构历史消息以形成真实聊天顺序。 */
    private void seed(long conversation,BusinessActor person){jdbc.update("INSERT INTO consultation_message(conversation_id,sender_user_id,body,request_id) VALUES(?,?,'历史消息',?)",conversation,person.userId(),UUID.randomUUID().toString());}
    /** 检查明确业务拒绝状态，不将SQL异常计为权限通过。 */
    private void status(int code,Runnable task){assertThatThrownBy(task::run).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(code));}

    /** 仅加载独立数据库、事务和需要的领域服务，不启动Web、MQ或定时任务。 */
    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement
    @Import(com.enjoyrent.promotion.PromotionMapperTestConfiguration.class)
    static class Config {
        /** 在随机测试库装入正式依赖结构及分享增量。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","create_promotion_tables.sql","create_discovery_tables.sql","create_booking_tables.sql","extend_wallet_for_rewards.sql","create_support_tables.sql","create_property_post_tables.sql","create_social_notification_tables.sql","create_post_comment_tables.sql","create_post_share_tables.sql");}
        /** 由测试资源统一关闭数据源。 */
        @Bean(destroyMethod="") DataSource source(WalletTestDatabase db){return db.source();}
        /** 复用真实参数化SQL和事务。 */
        @Bean JdbcTemplate jdbc(DataSource source){return new JdbcTemplate(source);}
        /** 注册正式业务存储。 */
        @Bean BusinessStore store(JdbcTemplate jdbc){return new BusinessStore(jdbc);}
        /** 共享正式JSON处理器。 */
        @Bean ObjectMapper json(){return new ObjectMapper();}
        /** 注册分享事务服务及提交后事件发布。 */
        @Bean PostShareService shares(BusinessStore store,ObjectMapper json,ApplicationEventPublisher events){return new PostShareService(store,json,events);}
        /** 注册消息读取服务，其他未调用领域依赖使用隔离替身。 */
        @Bean SupportService support(BusinessStore store,ObjectMapper json,ApplicationEventPublisher events){return new SupportService(store,mock(PromotionService.class),mock(BookingService.class),mock(LeaseService.class),mock(FileReferenceValidator.class),json,events);}
        /** 注册帖子点赞与计数的真实服务。 */
        @Bean PostCommentService posts(com.enjoyrent.promotion.mapper.PostCommentMapper comments,
                com.enjoyrent.promotion.mapper.CommunityPostMapper posts){
            return new PostCommentService(comments,posts,mock(com.enjoyrent.promotion.service.CommunityPostService.class));
        }
        /** 使用同一随机库事务管理器。 */
        @Bean PlatformTransactionManager transactions(DataSource source){return new DataSourceTransactionManager(source);}
    }
}
