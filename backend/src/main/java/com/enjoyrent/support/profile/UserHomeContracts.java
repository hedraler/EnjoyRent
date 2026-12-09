package com.enjoyrent.support.profile;

import com.enjoyrent.promotion.dto.PostCommentContracts.Author;
import java.util.List;

/** 个人主页公开资料与帖子卡片契约，不输出身份认证、角色、位置或联系方式。 */
public final class UserHomeContracts {
    /** 禁止实例化契约容器。 */
    private UserHomeContracts(){}
    /** 主页头部信息，关注与粉丝只计算当前启用的账号。 */
    public record Home(long userId,String username,String displayName,String bio,long followingCount,long followerCount,
                       Long avatarFileId,int membershipYears){}
    /** 通用帖子卡片，隐藏内容只允许通过本人的私有列表返回。 */
    public record HomePost(long id,Author author,String title,String body,List<Long> photoFileIds,
                           boolean promotion,String status,long version,long likeCount,boolean liked){}
}
