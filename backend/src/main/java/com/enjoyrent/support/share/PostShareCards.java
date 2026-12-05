package com.enjoyrent.support.share;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.support.SupportContracts.SharedPost;
import tools.jackson.databind.ObjectMapper;

/** 根据帖子当前公开状态读取聊天卡片，避免持久化正文快照使隐藏内容通过聊天重新暴露。 */
public final class PostShareCards {
    /** 禁止实例化只提供受限读取的工具。 */
    private PostShareCards(){}
    /** 只读取公开且作者账号启用的帖子，正文限制为280字符，首图仍走公开文件接口鉴权。 */
    public static SharedPost read(BusinessStore db,ObjectMapper json,long id){
        var row=db.one("SELECT p.id,p.title,p.body,p.photo_ids_json,p.author_user_id,u.username FROM community_post p JOIN app_user u ON u.id=p.author_user_id WHERE p.id=? AND p.status='PUBLIC' AND u.enabled=TRUE",id);
        if(row==null)return new SharedPost(id,false,null,null,null,null,null);
        var photos=json.readTree(row.text("photo_ids_json"));Long photo=photos.isArray() && photos.size()>0?photos.get(0).asLong():null;
        String body=row.text("body");if(body.length()>280)body=body.substring(0,280)+"…";
        return new SharedPost(id,true,row.text("title"),body,photo,row.number("author_user_id"),row.text("username"));
    }
}
