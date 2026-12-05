package com.enjoyrent.promotion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.enjoyrent.promotion.dto.GeolocationContracts.Region;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.net.http.*;

/** 隔离验证地图定位的GPS转换顺序、直辖市解析与失败回退。所有HTTP传输均使用替身，不调用真实地图服务或记录坐标。 */
class GeolocationServiceTest {
    /** GPS须先转换，直辖市city为空数组时使用省级市名。 */
    @Test
    @SuppressWarnings("unchecked")
    void convertsGpsBeforeReadingMunicipality() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> converted = mock(HttpResponse.class),
                located = mock(HttpResponse.class);
        when(converted.statusCode()).thenReturn(200);
        when(located.statusCode()).thenReturn(200);
        when(converted.body()).thenReturn("{\"status\":\"1\",\"locations\":\"116.4,39.9\"}");
        when(located.body())
                .thenReturn(
                        "{\"status\":\"1\",\"regeocode\":{\"addressComponent\":{\"province\":\"北京市\",\"city\":[],\"district\":\"朝阳区\"}}}");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(converted, located);
        var service = new GeolocationService("test-key", new ObjectMapper(), client);
        assertThat(service.locate(39.91, 116.41)).isEqualTo(new Region("北京市", "北京市", "朝阳区"));
        var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(requests.getAllValues().getFirst().uri().getPath())
                .endsWith("/coordinate/convert");
        assertThat(requests.getAllValues().getFirst().uri().getQuery()).contains("coordsys=gps");
        assertThat(requests.getAllValues().getLast().uri().getQuery())
                .contains("location=116.4,39.9");
    }

    /** 未配置或非法坐标不发送任何HTTP请求，供应商错误不能泄露密钥。 */
    @Test
    @SuppressWarnings("unchecked")
    void disabledInvalidAndProviderFailuresRemainSafe() throws Exception {
        HttpClient client = mock(HttpClient.class);
        var disabled = new GeolocationService("", new ObjectMapper(), client);
        assertThat(disabled.enabled()).isFalse();
        assertThatThrownBy(() -> disabled.locate(30, 120))
                .isInstanceOf(ResponseStatusException.class);
        var enabled = new GeolocationService("secret-key", new ObjectMapper(), client);
        assertThatThrownBy(() -> enabled.locate(Double.NaN, 120))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(client);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new java.io.IOException("secret-key"));
        assertThatThrownBy(() -> enabled.locate(30, 120)).hasMessageNotContaining("secret-key");
    }
}
