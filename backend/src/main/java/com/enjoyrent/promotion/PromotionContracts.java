package com.enjoyrent.promotion;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

/** 推广合作和社区接口的数据契约，承载公开内容、报价快照及版本化决定。所有账号、费率与合作状态由后端确定，客户端不能指定来源受益人。 */
public final class PromotionContracts {
    /** 禁止实例化契约容器。 */
    private PromotionContracts(){}
    /** 创作者身份申请，记录本人展示资料和对当前推广规则的确认。 */
    public record Enroll(@NotBlank @Size(max=40) String displayName,@NotNull @Size(max=500) String bio,@AssertTrue boolean agreeRules){}
    /** 一次合作报价，金额为分，到场和成交分别报价。 */
    public record Offer(@Positive long unitId,@Min(0) @Max(100000000) long arrivalFen,@Min(0) @Max(100000000) long dealFen,@NotNull Instant expiresAt,@NotNull UUID requestId){}
    /** 合作决定，版本防止旧页面覆盖，原因保留审计。 */
    public record Decision(@Min(0) long version,boolean approve,@NotBlank @Size(max=500) String reason){}
    /** 帖子内容输入，可选一个已经生效的本人推广合作。 */
    public record PostInput(@NotBlank @Size(max=100) String title,@NotBlank @Size(max=5000) String body,@NotNull @Size(max=9) List<@NotNull @Positive Long> photoFileIds,@Positive Long cooperationId,
                            @Size(max=50) String province,@Size(max=50) String city,@Size(max=50) String district){
        /** 兼容已有合作调用；普通帖仍须通过发布校验补齐地区。 */
        public PostInput(String title,String body,List<Long> photos,Long cooperationId){this(title,body,photos,cooperationId,"","","");}
    }
    /** 帖子下架决定，房东不拥有创作者帖子编辑权，管理员可作内容处理。 */
    public record Hide(@Min(0) long version,@NotBlank @Size(max=500) String reason){}
    /** 合作只读视图，明确展示两种奖励的总额、服务费与实得。 */
    public record Cooperation(long id,long unitId,long ownerUserId,long creatorUserId,long arrivalFen,long arrivalFeeFen,long arrivalNetFen,long dealFen,long dealFeeFen,long dealNetFen,int feePerMille,String rulesVersion,Instant expiresAt,String status,long version,String reason){}
    /** 公开帖子视图，失效合作保留内容历史，但房源卡不再产生新推广来源。 */
    public record Post(long id,long authorUserId,String title,String body,List<Long> photoFileIds,Long cooperationId,Long unitId,Long propertyId,boolean cardActive,String status,long version,Instant createdAt,
                       String province,String city,String district,String rentalMode,Long monthlyRentFen,boolean postViewed,boolean propertyViewed){
        /** 组合当前访问者独立的帖子及房源浏览状态，不改写公开内容。 */
        public Post withViews(boolean postViewed,boolean propertyViewed){return new Post(id,authorUserId,title,body,photoFileIds,cooperationId,unitId,propertyId,cardActive,status,version,createdAt,province,city,district,rentalMode,monthlyRentFen,postViewed,propertyViewed);}
    }
    /** 预约使用的推广来源快照，独立于之后的合作或帖子变化。 */
    public record Source(long touchId,long postId,long cooperationId,@JsonAlias("promoterUserId") long creatorUserId,long arrivalFen,long dealFen,int feePerMille,String rulesVersion){}
}
