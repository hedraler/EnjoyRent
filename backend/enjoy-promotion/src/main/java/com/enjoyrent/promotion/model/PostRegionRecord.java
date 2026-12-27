package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 普通社区帖子的行政区持久化记录，承载独立于房源卡片的省、市、区县信息。 */
@Getter
@Setter
public class PostRegionRecord {
    private Long postId;
    private String province;
    private String city;
    private String district;
}
