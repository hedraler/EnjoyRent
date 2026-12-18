package com.enjoyrent.support.share;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.support.SupportContracts.SharedPost;
import tools.jackson.databind.ObjectMapper;

/** 根据帖子当前公开状态读取聊天卡片，避免持久化正文快照使隐藏内容通过聊天重新暴露。 */
public final class PostShareCards {
    /** 禁止实例化只提供受限读取的工具。 */
    private PostShareCards(){}
    private static final String CARD_FIELDS =
            "p.id visible_post_id,p.title,p.body shared_body,p.photo_ids_json,p.author_user_id,u.username";
    private static final String PUBLIC_POST =
            "(community_post p JOIN app_user u ON u.id=p.author_user_id AND u.enabled=TRUE)";

    /** 保留文字消息和失效卡片的位置，停用作者与隐藏帖子均不投影任何内容。 */
    public static final String MESSAGE_SELECT = """
            SELECT m.id,m.sender_user_id,m.body,m.created_at,m.request_id,m.context_type,m.context_id,s.post_id,%s
            FROM consultation_message m
            LEFT JOIN message_post_share s ON s.message_id=m.id
            LEFT JOIN %s ON p.id=s.post_id AND p.status='PUBLIC'
            """.formatted(CARD_FIELDS,PUBLIC_POST);

    /** 按当前公开状态生成私信分享卡片。帖子隐藏、作者停用或记录不存在时只返回不可用标记与编号。 */
    public static SharedPost read(BusinessStore db,ObjectMapper json,long id) {
        var row=db.one("SELECT "+CARD_FIELDS+" FROM "+PUBLIC_POST+" WHERE p.id=? AND p.status='PUBLIC'",id);
        return card(row,json,id);
    }

    /** 摘要按 Unicode 码点截取，避免切断表情的 UTF-16 代理对。 */
    public static SharedPost card(Row row,ObjectMapper json,long id) {
        if(row==null || row.nullable("visible_post_id")==null) return new SharedPost(id,false,null,null,null,null,null);
        var photos=json.readTree(row.text("photo_ids_json"));
        Long photo=photos.isArray() && !photos.isEmpty()?photos.get(0).asLong():null;
        String body=row.text("shared_body");
        if(body.codePointCount(0,body.length())>280) body=body.substring(0,body.offsetByCodePoints(0,280))+"…";
        return new SharedPost(id,true,row.text("title"),body,photo,row.number("author_user_id"),row.text("username"));
    }
}
