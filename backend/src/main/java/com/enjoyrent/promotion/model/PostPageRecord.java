package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 承接列表中的帖子、公开作者名和普通帖地区。推广帖的地区仍取自授权对应的当前房源版本。 */
@Getter
@Setter
public class PostPageRecord extends CommunityPostRecord {
    private String province;
    private String city;
    private String district;
    private PromotionCardRecord.Card card;

    /** 将联查出的普通帖地区转换为与单篇详情相同的结构，兼容没有地区记录的早期帖子。 */
    public PostRegionRecord region() {
        if (province == null) {
            return null;
        }
        var region = new PostRegionRecord();
        region.setPostId(getId());
        region.setProvince(province);
        region.setCity(city);
        region.setDistrict(district);
        return region;
    }
}
