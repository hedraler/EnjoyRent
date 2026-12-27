package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class DisplayController {
    private final BusinessStore db;
    private final com.enjoyrent.promotion.Listings listings;

    @PostMapping("/internal/cooperation/parties")
    public Display.Parties participants(@RequestBody Long id) {
        InternalClient.require("trade","message");
        var r=db.one("SELECT owner_user_id,creator_user_id FROM cooperation WHERE id=?",id);
        if(r==null)throw missing();
        var result=new Display.Parties(r.number("owner_user_id"),r.number("creator_user_id"));
        var user=Delegation.actor();
        if(user.id()!=result.owner() && user.id()!=result.creator() && !user.roles().contains("ADMIN"))throw missing();
        return result;
    }
    private String placeholders(Display.Keys keys) {
        return String.join(",",Collections.nCopies(keys.ids().size(),"?"));
    }
    /** 管理员核验回避关系，隐藏的帖子也可在后台核验，绝不返回其正文。 */
    @PostMapping("/internal/moderation/posts")
    public List<Display.Interests> interests(@RequestBody Display.Keys keys){
        InternalClient.require("trade");
        if(!Delegation.actor().roles().contains("ADMIN"))throw forbidden();
        if(keys.ids().isEmpty())return List.of();
        return db.list("""
            SELECT p.id,p.author_user_id,c.owner_user_id,l.verified_owner_id
            FROM community_post p LEFT JOIN cooperation c ON c.id=p.cooperation_id
            LEFT JOIN unit_card u ON u.id=c.unit_id LEFT JOIN listing_card l ON l.id=u.property_id
            WHERE p.id IN (
            """+placeholders(keys)+")",keys.ids().toArray()).stream().map(r->
            new Display.Interests(r.number("id"),r.number("author_user_id"),r.nullable("owner_user_id"),
                    r.nullable("verified_owner_id"))).toList();
    }
    @PostMapping("/internal/posts/cards")
    public List<Display.Post> cards(@RequestBody Display.Keys query) {
        InternalClient.require("message","trade","search");
        if(query.ids().isEmpty())return List.of();
        var valid=listings.validPosts(query.ids());
        return db.list((db.postgres() ? """
              SELECT p.id,p.title,CASE WHEN CHAR_LENGTH(p.body)>280 THEN CONCAT(LEFT(p.body,280),'…') ELSE p.body END body,
              CAST((p.photo_ids_json #>> '{0}') AS bigint) photo,p.author_user_id,u.username
              FROM community_post p JOIN author_card u ON u.id=p.author_user_id AND u.enabled
              LEFT JOIN cooperation c ON c.id=p.cooperation_id
              WHERE p.status='PUBLIC' AND (p.cooperation_id IS NULL OR (c.status='ACTIVE' AND c.expires_at>CURRENT_TIMESTAMP(3)))
                AND p.id IN (%s)
              """ : """
              SELECT p.id,p.title,CASE WHEN CHAR_LENGTH(p.body)>280 THEN CONCAT(LEFT(p.body,280),'…') ELSE p.body END body,
              CAST(p.photo_ids_json->>'$[0]' AS UNSIGNED) photo,p.author_user_id,u.username
              FROM community_post p JOIN author_card u ON u.id=p.author_user_id AND u.enabled
              LEFT JOIN cooperation c ON c.id=p.cooperation_id
              WHERE p.status='PUBLIC' AND (p.cooperation_id IS NULL OR (c.status='ACTIVE' AND c.expires_at>CURRENT_TIMESTAMP(3)))
                AND p.id IN (%s)
              """).formatted(placeholders(query)),query.ids().toArray()).stream().filter(r->valid.contains(r.number("id"))).map(r->
                new Display.Post(r.number("id"),r.text("title"),r.text("body"),r.nullable("photo"),
                        r.number("author_user_id"),r.text("username"))).toList();
    }

    private static final String COMMENTS="""
            FROM property_post_comment c LEFT JOIN fact_version v ON
              v.object_kind='COMMENT' AND v.object_key=CAST(c.id AS CHAR CHARACTER SET ascii)
            """;
    private static final String COMMENTS_PG="""
            FROM property_post_comment c LEFT JOIN fact_version v ON
              v.object_kind='COMMENT' AND v.object_key=CAST(c.id AS text)
            """;
    @PostMapping("/internal/comments/visibility")
    public List<long[]> visible(@RequestBody Display.Keys query) {
        InternalClient.require("message");
        if(query.ids().isEmpty())return List.of();
        return db.list("SELECT c.id,COALESCE(v.revision,0) version "+(db.postgres() ? COMMENTS_PG : COMMENTS)+
                " WHERE c.deleted=FALSE AND c.id IN ("+placeholders(query)+")",query.ids().toArray()).stream()
                .map(r->new long[]{r.number("id"),r.number("version")}).toList();
    }

    @PostMapping("/internal/comments/page")
    public List<Display.Comment> comments(@RequestBody Display.Page page){
        InternalClient.require("message");
        if(page.limit()<1 || page.limit()>500)throw bad("分页超出范围");
        return db.list("SELECT c.*,COALESCE(v.revision,0) version,p.author_user_id reply_author "+(db.postgres() ? COMMENTS_PG : COMMENTS)+"""
             LEFT JOIN property_comment_reply cr ON cr.comment_id=c.id
             LEFT JOIN property_post_comment p ON p.id=cr.reply_to_comment_id
             WHERE c.id>? ORDER BY c.id LIMIT ?
             """,page.after(),page.limit()).stream().map(r->new Display.Comment(r.number("id"),r.number("property_id"),
                 r.number("version"),r.nullable("reply_author"),r.number("deleted")==1,
                 r.number("deleted")==1?null:r.text("body"))).toList();
    }

    @PostMapping("/internal/follows/page")
    public List<Display.Follow> follows(@RequestBody Display.FollowPage page) {
        InternalClient.require("message");
        if(page.limit()<1 || page.limit()>500)throw bad("分页超出范围");
        return db.list((db.postgres() ? """
             SELECT k.follower_user_id,k.followed_user_id,k.version,(f.follower_user_id IS NOT NULL) active
            FROM (
               SELECT follower_user_id,followed_user_id,0 version FROM user_follow f
                WHERE NOT EXISTS (SELECT 1 FROM fact_version v WHERE v.object_kind='FOLLOW'
                  AND v.object_key=CONCAT(f.follower_user_id,'_',f.followed_user_id))
               UNION ALL
               SELECT CAST(split_part(object_key,'_',1) AS bigint),
                      CAST(split_part(object_key,'_',-1) AS bigint),revision
               FROM fact_version WHERE object_kind='FOLLOW'
            ) k LEFT JOIN user_follow f USING(follower_user_id,followed_user_id)
            WHERE (k.follower_user_id,k.followed_user_id)>(?,?)
            ORDER BY k.follower_user_id,k.followed_user_id LIMIT ?
             """ : """
             SELECT k.follower_user_id,k.followed_user_id,k.version,(f.follower_user_id IS NOT NULL) active
            FROM (
               SELECT follower_user_id,followed_user_id,0 version FROM user_follow f
                WHERE NOT EXISTS (SELECT 1 FROM fact_version v WHERE v.object_kind='FOLLOW'
                  AND v.object_key=CONCAT(f.follower_user_id,'_',f.followed_user_id))
               UNION ALL
               SELECT CAST(SUBSTRING_INDEX(object_key,'_',1) AS UNSIGNED),
                      CAST(SUBSTRING_INDEX(object_key,'_',-1) AS UNSIGNED),revision
               FROM fact_version WHERE object_kind='FOLLOW'
            ) k LEFT JOIN user_follow f USING(follower_user_id,followed_user_id)
            WHERE (k.follower_user_id,k.followed_user_id)>(?,?)
            ORDER BY k.follower_user_id,k.followed_user_id LIMIT ?
             """),page.from(),page.to(),page.limit()).stream().map(r->new Display.Follow(r.number("follower_user_id"),
                    r.number("followed_user_id"),r.number("active")==1,r.number("version"))).toList();
    }
}
