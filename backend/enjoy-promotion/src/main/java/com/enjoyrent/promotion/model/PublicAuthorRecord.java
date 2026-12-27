package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 启用账号的最小公开资料查询结果，包含账号名、昵称和简介，不承载认证及联系方式。 */
@Getter
@Setter
public class PublicAuthorRecord {
    private Long id;
    private String username;
    private String displayName;
    private String bio;
    private Long avatarFileId;
}
