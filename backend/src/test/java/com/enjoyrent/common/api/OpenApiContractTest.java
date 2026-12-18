package com.enjoyrent.common.api;

import com.enjoyrent.EnjoyRentApplication;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ValueConstants;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 离线比对 Apifox 导入文件与实际编译的业务控制器，覆盖条件注册的演示和消息接口。
 * 路径、参数、请求体和响应字段随代码变化时，直接给出需要同步的业务操作。
 */
class OpenApiContractTest {
    private static final Map<String, Method> endpoints = new TreeMap<>();
    private static final Map<String, JsonNode> documented = new TreeMap<>();
    private static JsonNode spec;

    /** 仅读取应用主输出目录，避免把测试夹具的临时控制器或依赖库纳入公开清单。 */
    @BeforeAll
    static void collectEndpoints() throws ReflectiveOperationException, URISyntaxException, IOException {
        Path file = Path.of("docs/apifox/enjoy-rent.openapi.json");
        spec = JsonMapper.builder().build().readTree((Files.exists(file) ? file : Path.of("..").resolve(file)).toFile());
        spec.path("paths").properties().forEach(route -> route.getValue().properties().forEach(operation ->
                documented.put(operation.getKey() + " " + route.getKey(), operation.getValue())));

        Path root = Path.of(EnjoyRentApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var files = Files.walk(root.resolve("com/enjoyrent"))) {
            for (Path path : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                String name = root.relativize(path).toString().replace('\\', '/').replace('/', '.');
                Class<?> type = Class.forName(name.substring(0, name.length() - 6), false,
                        EnjoyRentApplication.class.getClassLoader());
                if (type.isAnnotationPresent(RestController.class)) {
                    register(type);
                }
            }
        }
        assertFalse(endpoints.isEmpty(), "未找到业务控制器");
    }

    /** 按 Spring 合并后的类和方法映射拼接路径，保留变量名称并去掉路径匹配正则。 */
    private static void register(Class<?> type) {
        var controller = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
        for (var method : type.getDeclaredMethods()) {
            var mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            if (mapping == null) {
                continue;
            }
            assertTrue(mapping.method().length > 0, method.toString());
            for (String base : paths(controller)) {
                for (String suffix : paths(mapping)) {
                    String path = (base + suffix).replaceAll("\\{(\\w+):[^}]+}", "{$1}");
                    for (var verb : mapping.method()) {
                        String key = verb.name().toLowerCase(Locale.ROOT) + " " + path;
                        assertNull(endpoints.put(key, method), "重复映射 " + key);
                    }
                }
            }
        }
    }

    /** 未指定路径的映射沿用已有前缀。 */
    private static String[] paths(RequestMapping mapping) {
        return mapping == null || mapping.path().length == 0 ? new String[]{""} : mapping.path();
    }

    /** 校验控制器覆盖范围、辅助操作、唯一的标识和导入目录。 */
    @Test
    void includesEveryOperationOnceInItsSourceModule() {
        Set<String> expected = new HashSet<>(endpoints.keySet());
        expected.addAll(List.of("head /api/files/{id}/content", "get /actuator/health", "get /actuator/health/infra"));
        Set<String> missing = new HashSet<>(expected);
        missing.removeAll(documented.keySet());
        Set<String> extra = new HashSet<>(documented.keySet());
        extra.removeAll(expected);
        assertTrue(missing.isEmpty() && extra.isEmpty(), () -> "遗漏操作 " + missing + "，多余操作 " + extra);
        Set<String> ids = new HashSet<>();
        documented.forEach((key, operation) -> {
            String id = operation.path("operationId").asString("");
            assertTrue(!id.isBlank() && ids.add(id), key);
            Method method = endpoints.get(key);
            if (method != null) {
                String module = method.getDeclaringClass().getPackageName().split("\\.")[2];
                assertEquals(module, operation.at("/tags/0").asString(), key);
                assertEquals(module, operation.path("x-apifox-folder").asString(), key);
                assertEquals(method.getName(), operation.path("x-source-method").asString(), key);
            }
        });
    }

    /** 逐个核对路径、查询、请求头、表单字段及可选请求体，并验证声明的 HTTP 成功码。 */
    @Test
    void documentsBoundParametersAndPayloads() {
        endpoints.forEach((key, method) -> {
            JsonNode operation = documented.get(key);
            assertNotNull(operation, key);
            JsonNode body = operation.path("requestBody");
            Map<String, Boolean> params = new TreeMap<>();
            for (var parameter : operation.path("parameters")) {
                String name = parameter.path("in").asString() + " " + parameter.path("name").asString();
                assertNull(params.put(name, parameter.path("required").asBoolean(false)), key + " " + name);
            }
            Map<String, Boolean> expected = new TreeMap<>();
            boolean hasBody = false;
            for (Parameter parameter : method.getParameters()) {
                var path = AnnotatedElementUtils.findMergedAnnotation(parameter, PathVariable.class);
                var query = AnnotatedElementUtils.findMergedAnnotation(parameter, RequestParam.class);
                var header = AnnotatedElementUtils.findMergedAnnotation(parameter, RequestHeader.class);
                var input = parameter.getAnnotation(RequestBody.class);
                if (path != null) {
                    expected.put("path " + name(path.name(), parameter), path.required());
                } else if (query != null && key.equals("post /api/files")) {
                    assertTrue(body.at("/content/multipart~1form-data/schema/properties").has(query.name()), key);
                    hasBody = true;
                } else if (query != null) {
                    expected.put("query " + name(query.name(), parameter),
                            query.required() && ValueConstants.DEFAULT_NONE.equals(query.defaultValue()));
                } else if (header != null) {
                    expected.put("header " + name(header.name(), parameter),
                            header.required() && ValueConstants.DEFAULT_NONE.equals(header.defaultValue()));
                } else if (input != null) {
                    hasBody = true;
                    assertEquals(input.required(), body.path("required").asBoolean(false), key);
                    checkShape(parameter.getParameterizedType(), body.at("/content/application~1json/schema"), key);
                }
            }
            assertEquals(expected, params, key);
            assertEquals(hasBody, !body.isMissingNode(), key);
            var status = AnnotatedElementUtils.findMergedAnnotation(method, ResponseStatus.class);
            String code = status == null ? "200" : String.valueOf(status.code().value());
            JsonNode response = operation.path("responses").path(code);
            assertTrue(response.isObject(), key + " HTTP " + code);
            if (!key.equals("get /api/files/{id}/content")) {
                checkShape(method.getGenericReturnType(), response.at("/content/application~1json/schema"), key);
            }
        });
    }

    /** 显式绑定名称优先，未填写时使用编译保留的 Java 参数名。 */
    private static String name(String declared, Parameter parameter) {
        return declared.isEmpty() ? parameter.getName() : declared;
    }

    /** 解析文档内引用、附带说明的单模型组合和允许空值的业务记录，不访问任何外部地址。 */
    private static JsonNode schema(JsonNode node) {
        if (node.has("oneOf")) {
            node = node.at("/oneOf/0");
        }
        if (node.has("allOf")) {
            assertEquals(1, node.path("allOf").size(), "多模型组合需要合并各自字段");
            node = node.at("/allOf/0");
        }
        if (node.has("$ref")) {
            String ref = node.path("$ref").asString();
            assertTrue(ref.startsWith("#/components/schemas/"), ref);
            node = spec.at(ref.substring(1));
        }
        return node;
    }

    /** 沿统一响应、分页、集合和嵌套记录比对字段，防止只补路径却遗漏版本或业务明细。 */
    private static void checkShape(Type type, JsonNode node, String context) {
        JsonNode resolved = schema(node);
        assertTrue(resolved.isObject(), context);
        JsonNode fields = resolved.path("properties");
        if (type instanceof ParameterizedType generic) {
            Type argument = generic.getActualTypeArguments()[0];
            if (generic.getRawType() == ApiResponse.class) {
                assertEquals(Set.of("code", "message", "data"), fields.propertyNames(), context);
                checkShape(argument, fields.path("data"), context + ".data");
            } else if (generic.getRawType() == PageResult.class) {
                assertEquals(Set.of("items", "page", "size", "total"), fields.propertyNames(), context);
                checkShape(argument, fields.at("/items/items"), context + ".items[]");
            } else if (generic.getRawType() == List.class) {
                checkShape(argument, resolved.path("items"), context + "[]");
            }
        } else if (type instanceof Class<?> record && record.isRecord()) {
            var components = record.getRecordComponents();
            var names = Arrays.stream(components).map(RecordComponent::getName).collect(Collectors.toSet());
            assertEquals(names, fields.propertyNames(), context);
            for (var field : components) {
                checkShape(field.getGenericType(), fields.path(field.getName()), context + "." + field.getName());
            }
        }
    }
}
