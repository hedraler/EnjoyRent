package com.enjoyrent.support.profile;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PostCommentContracts.Author;
import com.enjoyrent.support.profile.UserHomeContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 本人与他人主页的受限查询。公开内容、本人隐藏帖子和本人点赞记录分别限定查询条件。 */
@Service @RequiredArgsConstructor @Transactional(readOnly=true)
public class UserHomeService {
    private final BusinessStore db;
    private final ObjectMapper json;
    private static final String AUTHOR=" JOIN author_card u ON u.id=p.author_user_id LEFT JOIN author_card a ON a.id=u.id ";
    private static final String SELECT="SELECT p.*,u.username,COALESCE(a.display_name,u.username) display_name,COALESCE(a.bio,'') bio,a.avatar_file_id,"
        +"(SELECT COUNT(*) FROM community_post_like l WHERE l.post_id=p.id) like_count,"
        +"EXISTS(SELECT 1 FROM community_post_like l WHERE l.post_id=p.id AND l.user_id=?) liked";

    /** 公开读取用户展示资料与实时关注数，停用用户不提供主页。 */
    public Home home(long id){
        return home(id,true);
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private io.micrometer.core.instrument.MeterRegistry metrics;
    private Home home(long id,boolean countLookup){
        Row row=db.one("""
                SELECT u.id,u.enabled,u.username,u.created_at,COALESCE(p.display_name,u.username) display_name,
                       COALESCE(p.bio,'') bio,p.avatar_file_id FROM author_card u LEFT JOIN author_card p ON p.id=u.id WHERE u.id=?
                """,id);
        boolean available=row!=null && row.number("enabled")!=0;
        if (countLookup && metrics!=null) metrics.counter("enjoyrent.user.home.lookup","result",
                row==null?"missing":available?"found":"disabled").increment();
        if(!available)throw missing();
        long following=db.count("SELECT COUNT(*) FROM user_follow f JOIN author_card u ON u.id=f.followed_user_id AND u.enabled=TRUE WHERE f.follower_user_id=?",id);
        long followers=db.count("SELECT COUNT(*) FROM user_follow f JOIN author_card u ON u.id=f.follower_user_id AND u.enabled=TRUE WHERE f.followed_user_id=?",id);
        int years=MembershipAge.at(row.time("created_at"),java.time.Instant.now()).years();
        return new Home(id,row.text("username"),row.text("display_name"),row.text("bio"),following,followers,row.nullable("avatar_file_id"),years);
    }
    /** 他人主页仅返回公开帖子及经验证访问者的点赞状态。 */
    public PageResult<HomePost> posts(long id,Long viewer,int page,int size){
        home(id,false);
        return page(" FROM community_post p"+AUTHOR+" WHERE p.author_user_id=? AND p.status='PUBLIC' AND u.enabled=TRUE",new Object[]{id},"p.id DESC",viewer,page,size);
    }
    /** 本人帖子包括下架记录，账号身份只取JWT，不接受其他作者ID。 */
    public PageResult<HomePost> mine(BusinessActor actor,int page,int size){
        return page(" FROM community_post p"+AUTHOR+" WHERE p.author_user_id=? AND u.enabled=TRUE",new Object[]{actor.userId()},"p.id DESC",actor.userId(),page,size);
    }
    /** 仅本人可读的点赞记录，隐藏帖子和停用作者同时从结果及总数中排除。 */
    public PageResult<HomePost> liked(BusinessActor actor,int page,int size){
        return page(" FROM community_post_like own JOIN community_post p ON p.id=own.post_id"+AUTHOR+" WHERE own.user_id=? AND p.status='PUBLIC' AND u.enabled=TRUE",new Object[]{actor.userId()},"own.created_at DESC,p.id DESC",actor.userId(),page,size);
    }
    /** 分页列表与总数复用同一归属及可见条件，排序仅由服务端常量提供。 */
    private PageResult<HomePost> page(String from,Object[] filter,String order,Long viewer,int page,int size){
        PageResult.validate(page,size);
        var args=new ArrayList<Object>();args.add(viewer==null?-1L:viewer);args.addAll(Arrays.asList(filter));args.add(size);args.add((page-1)*size);
        return new PageResult<>(db.list(SELECT+from+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray()).stream().map(this::card).toList(),page,size,db.count("SELECT COUNT(*)"+from,filter));
    }
    /** 将数据库记录转换为卡片，不附带私有认证资料或登录权限。 */
    private HomePost card(Row row){
        var photos=new ArrayList<Long>();for(var photo:json.readTree(row.text("photo_ids_json")))photos.add(photo.asLong());
        return new HomePost(row.number("id"),new Author(row.number("author_user_id"),row.text("username"),row.text("display_name"),row.text("bio"),row.nullable("avatar_file_id")),row.text("title"),row.text("body"),photos,row.nullable("cooperation_id")!=null,row.text("status"),row.number("version"),row.number("like_count"),row.number("liked")!=0);
    }
}
