package com.enjoyrent.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册请求。
 * 只接收用户名和密码，用户ID、角色由后端决定。
 */
public record RegisterRequest(

        @NotBlank(message = "用户名不能为空")
        @Size(min = 4, max = 32, message = "用户名长度必须为4～32位")
        @Pattern(
                regexp = "[a-zA-Z0-9_]+",
                message = "用户名只能包含英文字母、数字和下划线"
        )
        String username,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 64, message = "密码长度必须为8～64位")
        @Pattern(
                regexp = "[!-~]+",
                message = "密码只能包含ASCII可见字符，不能包含空格"
        )
        String password

) {

    /**
     * 隐藏密码，避免打印整个请求对象时泄露明文。
     */
    @Override
    public String toString() {
        return "RegisterRequest[username=" + username + ", password=***]";
    }
}