package com.enjoyrent.promotion;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.PromotionContracts.Post;
import com.enjoyrent.catalog.service.PropertyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 发现页查询与本人浏览历史服务。找房仅检索当前有效的带图推广帖，按房源当前版本筛选；帖子阅读、房源阅读与推广归因分别保存。 */
@Service @RequiredArgsConstructor
public class DiscoveryService {
    private final BusinessStore db;
    private final PromotionService promotion;
    private final PropertyService properties;

    /** 组合公开首页及JWT本人历史，匿名不读取任何账户的浏览状态。 */
    @Transactional(readOnly=true)
    public PageResult<Post> home(String q,int page,int size,BusinessActor viewer){
        var data=promotion.browse(q,page,size);
        return new PageResult<>(data.items().stream().map(p->views(p,viewer)).toList(),page,size,data.total());
    }

    /** 在SQL分页前按地区、整租分间和月租过滤当前可推广房源，计数与结果使用同一组条件。 */
    @Transactional(readOnly=true)
    public PageResult<Post> find(String province,String city,String district,String q,String mode,Long minRent,Long maxRent,int page,int size,BusinessActor viewer){
        PageResult.validate(page,size);
        if(province.length()>50 || city.length()>50 || district.length()>50 || q.length()>100 || !Set.of("","WHOLE","ROOM").contains(mode))throw bad("筛选条件不合法");
        if((minRent!=null && (minRent<0 || minRent>100000000)) || (maxRent!=null && (maxRent<0 || maxRent>100000000)) || (minRent!=null && maxRent!=null && minRent>maxRent))throw bad("租金范围不合法");
        StringBuilder sql=new StringBuilder("""
             FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
             JOIN app_user a ON a.id=c.creator_user_id
             JOIN rental_unit u ON u.id=c.unit_id JOIN rental_property h ON h.id=u.property_id
             JOIN property_revision r ON r.property_id=h.id AND r.revision_number=h.revision_number
             JOIN JSON_TABLE(r.snapshot_json,'$.units[*]' COLUMNS(unit_id BIGINT PATH '$.id',rent BIGINT PATH '$.monthlyRentFen' NULL ON EMPTY)) current_unit ON current_unit.unit_id=u.id
             WHERE p.status='PUBLIC' AND JSON_LENGTH(p.photo_ids_json)>0
             AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND a.enabled=TRUE
             AND h.status='APPROVED' AND h.published=TRUE
             AND c.creator_user_id<>h.owner_user_id
             AND NOT EXISTS(SELECT 1 FROM owner_profile o WHERE o.user_id=c.creator_user_id AND o.verified_owner_id=h.verified_owner_id)
             AND NOT EXISTS(SELECT 1 FROM lease_intent i WHERE i.unit_id=u.id AND i.status='ACTIVE')
            """);
        List<Object> args=new ArrayList<>();
        for(var entry:Map.of("province",province,"city",city,"district",district).entrySet()){
            if(!entry.getValue().isBlank()){
                // 仅移除城市末尾的“市”以兼容历史“杭州”和定位“杭州市”，不猜测省份或区县。
                if(entry.getKey().equals("city")){sql.append(" AND TRIM(TRAILING '市' FROM JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.input.city')))=?");args.add(entry.getValue().trim().replaceFirst("市$",""));}
                else {sql.append(" AND JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.input."+entry.getKey()+"'))=?");args.add(entry.getValue().trim());}
            }
        }
        if(!q.isBlank()){sql.append(" AND (LOCATE(?,p.title)>0 OR LOCATE(?,p.body)>0)");args.add(q.trim());args.add(q.trim());}
        if(!mode.isEmpty()){sql.append(" AND h.rental_mode=?");args.add(mode);}
        if(minRent!=null){sql.append(" AND current_unit.rent>=?");args.add(minRent);}
        if(maxRent!=null){sql.append(" AND current_unit.rent<=?");args.add(maxRent);}
        long total=db.count("SELECT COUNT(*)"+sql,args.toArray());
        List<Object> paged=new ArrayList<>(args);paged.add(size);paged.add((page-1)*size);
        var items=db.list("SELECT p.id"+sql+" ORDER BY p.id DESC LIMIT ? OFFSET ?",paged.toArray()).stream().map(row->views(promotion.detail(row.number("id")),viewer)).toList();
        return new PageResult<>(items,page,size,total);
    }

    /** 确认公开帖子仍可读取后幂等保存本人阅读；绝不创建推广来源。 */
    @Transactional
    public void viewPost(long id,BusinessActor actor){promotion.detail(id);db.update("INSERT INTO user_post_view(user_id,post_id) VALUES(?,?) ON DUPLICATE KEY UPDATE viewed_at=CURRENT_TIMESTAMP(3)",actor.userId(),id);}

    /** 确认实际房源公开可读后幂等保存本人房源阅读，与所有关联推广帖共享房源状态。 */
    @Transactional
    public void viewProperty(long id,BusinessActor actor){properties.publicDetail(id);db.update("INSERT INTO user_property_view(user_id,property_id) VALUES(?,?) ON DUPLICATE KEY UPDATE viewed_at=CURRENT_TIMESTAMP(3)",actor.userId(),id);}

    /** 从服务器身份读取两种独立历史，客户端不能传入查询用户ID。 */
    private Post views(Post post,BusinessActor viewer){
        if(viewer==null)return post;
        boolean read=db.count("SELECT COUNT(*) FROM user_post_view WHERE user_id=? AND post_id=?",viewer.userId(),post.id())>0;
        boolean home=post.propertyId()!=null && db.count("SELECT COUNT(*) FROM user_property_view WHERE user_id=? AND property_id=?",viewer.userId(),post.propertyId())>0;
        return post.withViews(read,home);
    }
}
