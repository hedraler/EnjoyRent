package com.enjoyrent.promotion.service;

import com.enjoyrent.promotion.dto.GeolocationContracts.Region;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;

/** GPS行政区解析服务，负责有界地图调用、坐标转换及省市区提取。地图密钥仅在服务端使用，精确坐标不持久化。 */
@Service
public class GeolocationService {

    private final String key;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Semaphore permits = new Semaphore(2);

    /** 创建固定HTTPS端点使用的传输组件，设置连接超时并禁止重定向。 */
    @Autowired
    public GeolocationService(@Value("${app.location.amap-key:}") String key, ObjectMapper json) {
        this(
                key,
                json,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    /** 为同包隔离测试注入HTTP组件，测试不向真实地图服务发送请求。 */
    GeolocationService(String key, ObjectMapper json, HttpClient http) {
        this.key = key;
        this.json = json;
        this.http = http;
    }

    /** 返回服务是否已配置，不向客户端暴露密钥。 */
    public boolean enabled() {
        return !key.isBlank();
    }

    /** 将WGS84坐标转换为高德坐标后解析行政区，并限制并行请求数量。 */
    public Region locate(double latitude, double longitude) {
        if (!Double.isFinite(latitude)
                || !Double.isFinite(longitude)
                || latitude < -90
                || latitude > 90
                || longitude < -180
                || longitude > 180) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "定位坐标不合法");
        }
        if (!enabled()) {
            throw unavailable();
        }
        if (!permits.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "定位请求较多，请稍后重试或手动选择地区");
        }
        try {
            String coordinates = String.format(Locale.ROOT, "%.6f,%.6f", longitude, latitude);
            JsonNode converted =
                    call(
                            "/v3/assistant/coordinate/convert?coordsys=gps&locations="
                                    + encode(coordinates));
            String location = converted.path("locations").asText("");
            if (!location.matches("-?\\d+(\\.\\d+)?,-?\\d+(\\.\\d+)?")) {
                throw unavailable();
            }
            var address =
                    call("/v3/geocode/regeo?extensions=base&location=" + encode(location))
                            .path("regeocode")
                            .path("addressComponent");
            String province = address.path("province").asText("");
            String city = address.path("city").isTextual() ? address.path("city").asText("") : "";
            // 直辖市的city可能为空数组，此时使用省级名称。
            if (city.isBlank() && Set.of("北京市", "上海市", "天津市", "重庆市").contains(province)) {
                city = province;
            }
            if (province.isBlank() || city.isBlank()) {
                throw unavailable();
            }
            return new Region(province, city, address.path("district").asText(""));
        } finally {
            permits.release();
        }
    }

    /** 调用固定地图端点，统一供应商错误以避免泄露密钥及精确坐标。 */
    private JsonNode call(String path) {
        try {
            var request =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "https://restapi.amap.com"
                                                    + path
                                                    + "&key="
                                                    + encode(key)))
                            .timeout(Duration.ofSeconds(4))
                            .GET()
                            .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body().length() > 100000) {
                throw unavailable();
            }
            var result = json.readTree(response.body());
            if (!"1".equals(result.path("status").asText(""))) {
                throw unavailable();
            }
            return result;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    /** 编码坐标及密钥的查询参数值，不将其直接作为URL片段。 */
    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** 统一表示未配置、超时和供应商失败，客户端可继续手动选区。 */
    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "自动定位暂不可用，请手动选择省市区");
    }
}
