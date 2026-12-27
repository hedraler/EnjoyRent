package com.enjoyrent.identity.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户账号的持久化实体，对应app_user表，承载账号ID、用户名、密码哈希、启用状态和时间信息。
 * 作为Mapper与账号业务服务之间的数据载体，密码字段只保存哈希，创建及更新时间由数据库维护。
 */
@Getter
@Setter
@TableName("app_user")
public class AppUser {

    // 主键由 MySQL 自增生成，插入后回填到此字段。
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String username;

    @TableField("password_hash")
    private String passwordHash;

    private Boolean enabled;

    // 创建和更新时间交给数据库维护。
    // NEVER 表示 MyBatis-Plus 生成 INSERT、UPDATE 时不写入该字段。
    @TableField(
            value = "created_at",
            insertStrategy = FieldStrategy.NEVER,
            updateStrategy = FieldStrategy.NEVER
    )
    private Instant createdAt;

    @TableField(
            value = "updated_at",
            insertStrategy = FieldStrategy.NEVER,
            updateStrategy = FieldStrategy.NEVER
    )
    private Instant updatedAt;


}