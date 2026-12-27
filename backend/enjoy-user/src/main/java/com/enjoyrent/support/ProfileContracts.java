package com.enjoyrent.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
/** 通知、咨询、收藏与运营申诉的数据契约，负责定义有界文本和只读处理结果。业务对象归属及消息接收人由后端核实，私有证据不进入公开内容。 */
public final class ProfileContracts {
    /** 禁止实例化契约容器。 */
    private ProfileContracts(){}
    /** 仅供当前账号读取，公开名片另有独立的返回类型。 */
    public record Profile(long userId,String username,String displayName,String bio,Long avatarFileId,
                          String email,String contact,java.time.LocalDate joinedOn,int membershipYears){}
    /** 旧客户端只传名称和简介时，保留该账号原有的头像和联系方式。空字符串清除相应联系方式。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"id","userId","username","createdAt","joinedOn","membershipYears"})
    public record ProfileUpdate(
            @NotBlank @org.hibernate.validator.constraints.CodePointLength(max=40) String displayName,
            @org.hibernate.validator.constraints.CodePointLength(max=500) String bio,
            @Positive Long avatarFileId, @Email @Size(max=254) String email,
            @org.hibernate.validator.constraints.CodePointLength(max=100) @Pattern(regexp="[^\\p{Cntrl}]*") String contact) {
        /** 去除资料字段首尾空白。未填的简介按空串处理，邮箱和联系方式保留空值以区分未修改与主动清空。 */
        public ProfileUpdate {
            displayName=displayName==null?null:displayName.strip();
            bio=bio==null?"":bio.strip();
            email=email==null?null:email.strip();
            contact=contact==null?null:contact.strip();
        }
    }
}
