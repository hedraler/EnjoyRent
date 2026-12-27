package com.enjoyrent.owner.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;

/** 已核实产权人的稳定身份记录，使用带密钥的证件摘要关联同一自然人。供多个账号共享身份及后续跨房源奖励去重使用，不对外返回摘要。 */
@Getter @Setter @TableName("verified_owner")
public class VerifiedOwner {
    @TableId(type = IdType.AUTO) private Long id;
    private String identityHash;
    private String legalName;
}
