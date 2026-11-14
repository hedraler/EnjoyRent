package com.enjoyrent.infrastructure.file.model;

/**
 * 文件操作身份的数据载体，承载当前用户ID和管理员标记，供文件服务判断登录、归属及读取权限。
 * 由后端认证结果构造，不接受客户端自行声明身份；用户ID为空时表示未登录。
 */
public record FileActor(Long userId, boolean administrator) {
    /** 判断当前身份是否已登录，不能仅凭角色标记认定登录。 */
    public boolean authenticated() {
        return userId != null && userId > 0;
    }
}
