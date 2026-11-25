package com.enjoyrent.promotion;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Semaphore;

/** 将浏览器GPS坐标解析为省市区，不保存精确坐标。高德Web服务Key仅由服务端环境提供，未配置时保持关闭并允许手动选区。 */
@Service
public class GeolocationService {
    private final String key;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Semaphore permits=new Semaphore(2);

    /** 使用固定的高德HTTPS端点和有界超时创建定位适配器，不开放任意代理地址。 */
    @Autowired
    public GeolocationService(@Value("${app.location.amap-key:}") String key,ObjectMapper json){this(key,json,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build());}

    /** 允许隔离测试注入HTTP传输组件，测试不向地图服务发送真实定位。 */
    GeolocationService(String key,ObjectMapper json,HttpClient http){this.key=key;this.json=json;this.http=http;}

    /** 返回是否配置定位服务，不向浏览器暴露Key。 */
    public boolean enabled(){return !key.isBlank();}

    /** 省市区结果不包含精确街道、房屋或坐标；accuracy仅由浏览器在界面提示。 */
    public record Region(String province,String city,String district){}

    /** 先把WGS84转成高德坐标再逆解析，不能将浏览器GPS直接当作GCJ02使用。 */
    public Region locate(double latitude,double longitude){
        if(!Double.isFinite(latitude) || !Double.isFinite(longitude) || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"定位坐标不合法");
        if(!enabled())throw unavailable();
        if(!permits.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"定位请求较多，请稍后重试或手动选择地区");
        try {
            String coordinates=String.format(Locale.ROOT,"%.6f,%.6f",longitude,latitude);
            JsonNode converted=call("/v3/assistant/coordinate/convert?coordsys=gps&locations="+encode(coordinates));
            String location=converted.path("locations").asText("");
            if(!location.matches("-?\\d+(\\.\\d+)?,-?\\d+(\\.\\d+)?"))throw unavailable();
            var address=call("/v3/geocode/regeo?extensions=base&location="+encode(location)).path("regeocode").path("addressComponent");
            String province=address.path("province").asText("");
            String city=address.path("city").isTextual()?address.path("city").asText(""):"";
            // 直辖市响应的city可能为空数组，此时城市等于省级直辖市。
            if(city.isBlank() && java.util.Set.of("北京市","上海市","天津市","重庆市").contains(province))city=province;
            if(province.isBlank() || city.isBlank())throw unavailable();
            return new Region(province,city,address.path("district").asText(""));
        } finally {permits.release();}
    }

    /** 调用白名单地图端点，失败只返回通用提示，避免异常内容泄露密钥或坐标。 */
    private JsonNode call(String path){
        try {
            var req=HttpRequest.newBuilder(URI.create("https://restapi.amap.com"+path+"&key="+encode(key))).timeout(Duration.ofSeconds(4)).GET().build();
            var response=http.send(req,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200 || response.body().length()>100000)throw unavailable();
            var result=json.readTree(response.body());if(!"1".equals(result.path("status").asText("")))throw unavailable();return result;
        } catch(InterruptedException error){Thread.currentThread().interrupt();throw unavailable();}
        catch(Exception error){throw unavailable();}
    }

    /** 编码坐标或Key查询值，不把配置当作URL片段拼接。 */
    private String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}

    /** 统一表示服务缺失、超时及供应商失败，前端保留手动筛选入口。 */
    private ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"自动定位暂不可用，请手动选择省市区");}
}
