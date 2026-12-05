package com.enjoyrent.promotion.dto;

import jakarta.validation.constraints.*;

/** 定位接口的数据契约，承载浏览器GPS输入与最小行政区结果，不携带地图密钥或精确地址。 */
public final class GeolocationContracts {

    /** 禁止实例化定位数据契约容器。 */
    private GeolocationContracts() {
    }

    /** 浏览器临时提交的GPS经纬度，使用请求体传递且不持久化。 */
    public record Coordinates(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude) {}

    /** 行政区解析结果，仅包含省、市、区县，不包含街道、房屋或坐标。 */
    public record Region(String province, String city, String district) {}
}
