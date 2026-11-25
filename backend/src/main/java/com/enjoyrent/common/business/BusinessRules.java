package com.enjoyrent.common.business;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;

/** 跨业务使用的纯规则工具，集中提供金额舍入、时间边界及一致的失败语义。不读取请求身份或数据库，不替代领域服务的权限和事务校验。 */
public final class BusinessRules {
    /** 禁止实例化静态规则容器。 */
    private BusinessRules(){}
    /** 将0.6%逐笔服务费四舍五入到整数分。 */
    public static long fee(long gross){if(gross<0 || gross>100000000)throw bad("奖励金额超出范围");return (Math.multiplyExact(gross,6)+500)/1000;}
    /** 判断截止时刻是否已到，等于截止也属于过期。 */
    public static boolean expired(Instant deadline,Instant now){return !deadline.isAfter(now);}
    /** 创建固定业务参数错误。 */
    public static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
    /** 创建业务状态冲突。 */
    public static ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
    /** 创建避免资源枚举的统一未找到响应。 */
    public static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"记录不存在或不可访问");}
    /** 创建明确的权限拒绝。 */
    public static ResponseStatusException forbidden(){return new ResponseStatusException(HttpStatus.FORBIDDEN,"无权执行此操作");}
}
