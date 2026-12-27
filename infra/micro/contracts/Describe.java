import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.*;
import java.lang.reflect.*;
import java.math.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.jar.JarFile;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 读取当前可部署包中的 Spring MVC 注解和 DTO。无 Spring 上下文、数据库、网络或运行配置。 */
public final class Describe {
    private final Map<String,Object> definitions = new TreeMap<>();
    private final Map<String,Object> operations = new TreeMap<>();

    private static Map<String,Object> object(Object... entries) {
        Map<String,Object> out=new LinkedHashMap<>();
        for (int i=0;i<entries.length;i+=2) out.put(entries[i].toString(),entries[i+1]);
        return out;
    }
    private static String[] paths(RequestMapping m) {
        return m==null || m.path().length==0 ? new String[]{""} : m.path();
    }
    private static String name(String value, Parameter p) {
        if (value.isEmpty() && !p.isNamePresent()) throw new IllegalArgumentException("Compile with -parameters");
        return value.isEmpty()?p.getName():value;
    }
    private static boolean required(AnnotatedElement field) {
        return field.isAnnotationPresent(NotBlank.class) || field.isAnnotationPresent(NotNull.class)
                || field.isAnnotationPresent(NotEmpty.class);
    }
    private static void constraints(AnnotatedElement field,Map<String,Object> schema) {
        var size=field.getAnnotation(Size.class);
        boolean array="array".equals(schema.get("type"));
        if (size!=null) {
            if (size.min()>0) schema.put(array?"minItems":"minLength",size.min());
            if (size.max()<Integer.MAX_VALUE) schema.put(array?"maxItems":"maxLength",size.max());
        }
        if (field.isAnnotationPresent(NotBlank.class)) schema.putIfAbsent("minLength",1);
        var pattern=field.getAnnotation(Pattern.class);
        if (pattern!=null && !pattern.regexp().contains("(?") && !pattern.regexp().contains("\\p"))
            schema.put("pattern","^(?:"+pattern.regexp()+")$");
        if (field.isAnnotationPresent(Email.class)) schema.put("format","email");
        if (field.isAnnotationPresent(Positive.class)) schema.put("minimum",1);
        if (field.isAnnotationPresent(PositiveOrZero.class)) schema.put("minimum",0);
        if (field.isAnnotationPresent(Min.class)) schema.put("minimum",field.getAnnotation(Min.class).value());
        if (field.isAnnotationPresent(Max.class)) schema.put("maximum",field.getAnnotation(Max.class).value());
    }

    private Map<String,Object> shape(Type type) throws ReflectiveOperationException {
        if (type instanceof ParameterizedType p && p.getRawType() instanceof Class<?> raw) {
            var args=p.getActualTypeArguments();
            if (Collection.class.isAssignableFrom(raw))
                return object("type","array","items",shape(args[0]));
            if (Map.class.isAssignableFrom(raw))
                return object("type","object","additionalProperties",shape(args[1]));
            var inner=shape(args[0]);
            return switch (raw.getName()) {
                case "com.enjoyrent.common.api.ApiResponse" -> object("type","object",
                    "required",List.of("code","message","data"),"properties",
                    object("code",shape(int.class),"message",shape(String.class),"data",inner));
                case "com.enjoyrent.common.api.PageResult" -> object("type","object","properties",
                    object("items",object("type","array","items",inner),"page",shape(int.class),
                           "size",shape(int.class),"total",shape(long.class)));
                case "java.util.Optional","org.springframework.http.ResponseEntity" -> inner;
                default -> throw new IllegalArgumentException("Unmapped generic "+type.getTypeName());
            };
        }
        if (!(type instanceof Class<?> c)) return object();
        if (c==Void.class || c==void.class) return object("type","null");
        if (c==Object.class || c.getName().startsWith("tools.jackson.databind.")) return object();
        if (c==boolean.class || c==Boolean.class) return object("type","boolean");
        if (c==long.class || c==Long.class || c==BigInteger.class) return object("type","integer","format","int64");
        if (c==int.class || c==Integer.class || c==Short.class || c==short.class) return object("type","integer","format","int32");
        if (c==double.class || c==float.class || Number.class.isAssignableFrom(c)) return object("type","number");
        if (c==String.class || c==LocalTime.class) return object("type","string");
        if (c==UUID.class) return object("type","string","format","uuid");
        if (c==LocalDate.class) return object("type","string","format","date");
        if (c==Instant.class || c==OffsetDateTime.class || c==ZonedDateTime.class)
            return object("type","string","format","date-time");
        if (c==LocalDateTime.class) return object("type","string","description","本地日期时间");
        if (c.isEnum()) return object("type","string","enum",Arrays.stream(c.getEnumConstants()).map(x->((Enum<?>)x).name()).toList());
        if (c.isArray()) return object("type","array","items",shape(c.getComponentType()));
        if (c.getName().startsWith("org.springframework.core.io.") || c.getSimpleName().equals("MultipartFile"))
            return object("type","string","format","binary");
        if (!c.isRecord() && !c.getName().startsWith("com.enjoyrent."))
            throw new IllegalArgumentException("Unmapped type "+c.getName());
        String id=c.getName().replace("com.enjoyrent.","").replace('$','.');
        if (!definitions.containsKey(id)) {
            var fields=object();
            var needed=new ArrayList<String>();
            var schema=object("type","object","properties",fields);
            definitions.put(id,schema);
            for (var field:c.getDeclaredFields()) {
                if (field.isSynthetic() || Modifier.isStatic(field.getModifiers()) ||
                        field.isAnnotationPresent(JsonIgnore.class)) continue;
                if (!c.isRecord()) {
                    String suffix=Character.toUpperCase(field.getName().charAt(0))+field.getName().substring(1);
                    var getter=Arrays.stream(c.getMethods()).filter(m->m.getParameterCount()==0 &&
                            (m.getName().equals("get"+suffix) || m.getName().equals("is"+suffix))).findFirst();
                    if (getter.isEmpty() || getter.get().isAnnotationPresent(JsonIgnore.class)) continue;
                }
                var annotation=field.getAnnotation(JsonProperty.class);
                String key=annotation==null || annotation.value().isEmpty()?field.getName():annotation.value();
                var item=shape(field.getGenericType());
                constraints(field,item);
                if (required(field) || field.getType().isPrimitive()) needed.add(key);
                if (key.equals("email")) item.put("format","email");
                if (key.equals("password") || key.equals("code") && c.getSimpleName().equals("RegisterRequest")) {
                    item.put("writeOnly",true);
                    item.put("format","password");
                }
                if (key.endsWith("Fen")) item.put("description","人民币分");
                fields.put(key,item);
            }
            if (fields.isEmpty()) throw new IllegalArgumentException("No properties for "+id);
            if (!needed.isEmpty()) schema.put("required",needed);
        }
        return object("$ref","#/components/schemas/"+id);
    }

    private void operation(String verb,String path,Method method) throws ReflectiveOperationException {
        var name=method.getDeclaringClass().getName();
        var response=AnnotatedElementUtils.findMergedAnnotation(method, ResponseStatus.class);
        String status=response==null?"200":String.valueOf(response.code().value());
        var args=new ArrayList<Map<String,Object>>();
        var op=object("method",method.getName(),"controller",name,"status",status,
                "parameters",args,"response",shape(method.getGenericReturnType()));
        var parts=object();
        var mandatory=new ArrayList<String>();
        for (var p:method.getParameters()) {
            var body=p.getAnnotation(RequestBody.class);
            if (body!=null) {
                op.put("requestBody",object("required",body.required(),"content",
                        object("application/json",object("schema",shape(p.getParameterizedType())))));
                continue;
            }
            var variable=AnnotatedElementUtils.findMergedAnnotation(p,PathVariable.class);
            var query=AnnotatedElementUtils.findMergedAnnotation(p,RequestParam.class);
            var header=AnnotatedElementUtils.findMergedAnnotation(p,RequestHeader.class);
            if (variable==null && query==null && header==null) continue;
            String key=name(variable!=null?variable.name():query!=null?query.name():header.name(),p);
            var type=shape(p.getParameterizedType());
            if (path.equals("/api/files") && verb.equals("post") && query!=null) {
                parts.put(key,type);
                if (query.required() && query.defaultValue().equals(ValueConstants.DEFAULT_NONE)) mandatory.add(key);
                continue;
            }
            var fallback=query!=null?query.defaultValue():header!=null?header.defaultValue():ValueConstants.DEFAULT_NONE;
            boolean required=variable!=null || (query!=null?query.required():header.required())
                    && fallback.equals(ValueConstants.DEFAULT_NONE);
            if (!fallback.equals(ValueConstants.DEFAULT_NONE)) {
                Object value=switch (String.valueOf(type.get("type"))) {
                    case "integer" -> Long.parseLong(fallback);
                    case "boolean" -> Boolean.parseBoolean(fallback);
                    default -> fallback;
                };
                type.put("default",value);
            }
            constraints(p,type);
            args.add(object("in",variable!=null?"path":query!=null?"query":"header","name",key,
                    "required",required,"schema",type));
        }
        if (!parts.isEmpty()) op.put("requestBody",object("required",true,"content",object(
                "multipart/form-data",object("schema",object("type","object","properties",parts,"required",mandatory)))));
        if (operations.put(verb+" "+path,op)!=null) throw new IllegalArgumentException("Duplicate mapping "+path);
    }

    private void collect(Class<?> controller) throws ReflectiveOperationException {
        var root=AnnotatedElementUtils.findMergedAnnotation(controller,RequestMapping.class);
        var methods=controller.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(Method::toGenericString));
        for (var method:methods) {
            var mapping=AnnotatedElementUtils.findMergedAnnotation(method,RequestMapping.class);
            if (mapping==null) continue;
            for (var base:paths(root)) for (var suffix:paths(mapping)) {
                var path=(base+suffix).replaceAll("\\{(\\w+):[^}]+}", "{$1}");
                // The public business notice includes this typed snapshot plus the message-owned notice.
                if (path.equals("/internal/letters/detail")) shape(method.getGenericReturnType());
                if (!path.startsWith("/api/")) continue;
                if (mapping.method().length==0) throw new IllegalArgumentException("Missing verb "+path);
                for (var verb:mapping.method()) {
                    try {
                        operation(verb.name().toLowerCase(Locale.ROOT),path,method);
                    } catch (Exception e) {
                        throw new IllegalArgumentException(verb+" "+path+" "+method.getName(),e);
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var doc=new Describe();
        try (var jar=new JarFile(args[0])) {
            var names=jar.stream().map(e->e.getName())
                    .filter(s->s.startsWith("BOOT-INF/classes/com/enjoyrent/") && s.endsWith(".class"))
                    .map(s->s.substring("BOOT-INF/classes/".length(),s.length()-6).replace('/','.')).sorted().toList();
            for (var name:names) {
                Class<?> c=Class.forName(name,false,Thread.currentThread().getContextClassLoader());
                if (c.isAnnotationPresent(RestController.class)) doc.collect(c);
            }
        }
        if (doc.operations.isEmpty()) throw new IllegalStateException("No endpoints");
        var mapper=JsonMapper.builder().build();
        Files.write(Path.of(args[1]),mapper.writeValueAsBytes(object("ops",doc.operations,"schemas",doc.definitions)));
    }
}
