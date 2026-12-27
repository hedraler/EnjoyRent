package com.enjoyrent.common.api;

import java.util.List;

/** 有界分页结果，承载记录列表、页码、每页数量和总记录数。供房源浏览及管理队列使用，避免一次返回全部数据。 */
public record PageResult<T>(List<T> items, int page, int size, long total) {
    /** 校验页码与每页数量，限制单次读取规模。 */
    public static void validate(int page, int size) {
        if (page < 1 || page > 10000 || size < 1 || size > 50) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "分页参数不合法");
        }
    }
}
