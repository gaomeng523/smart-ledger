package com.smartledger.contract;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.dto.response.DuplicateResultDTO;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** 读取 MVC 实际映射与 Jackson 属性，契约中忽略内部包名。 */
final class HttpContract {

    private static final String PACKAGE_PREFIX = "(?:[a-z][a-z0-9_]*\\.)+";

    private final ObjectMapper json = new ObjectMapper();
    private final Set<String> schemas = new TreeSet<>();
    private final Set<String> visited = new TreeSet<>();
    private final List<String> endpoints = new ArrayList<>();
    private int controllers;

    void inspect() {
        // 1. 仅注册控制器定义，延迟构造，避免启动数据源、定时任务和外部客户端。
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            var definitions = scanner.findCandidateComponents("com.smartledger");
            controllers = definitions.size();
            for (var definition : definitions) {
                definition.setLazyInit(true);
                context.registerBeanDefinition(definition.getBeanClassName(), definition);
            }
            context.refresh();
            var mapping = new RequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.afterPropertiesSet();

            // 2. 逐个记录请求位置、类型、必填标记、默认值和泛型响应。
            mapping.getHandlerMethods().forEach((info, handler) -> {
                var method = handler.getMethod();
                String args = Arrays.stream(method.getParameters()).map(this::argument)
                        .collect(Collectors.joining(", "));
                String result = describe(method.getGenericReturnType(), false);
                for (String path : info.getPatternValues()) {
                    var verbs = info.getMethodsCondition().getMethods();
                    if (verbs.isEmpty()) {
                        throw new AssertionError("接口未指定 HTTP 方法：" + path);
                    }
                    for (var verb : verbs) {
                        endpoints.add(verb + " " + path + " (" + args + ") -> " + result);
                    }
                }
            });
        }
        // 3. 业务错误 1005 的 data 不在控制器的成功返回签名里。
        inspectFields(json.constructType(DuplicateResultDTO.class), false);
        endpoints.sort(null);
    }

    private String argument(Parameter parameter) {
        String type = describe(parameter.getParameterizedType(), true);
        RequestParam query = parameter.getAnnotation(RequestParam.class);
        if (query != null) {
            String name = query.name().isBlank() ? query.value() : query.name();
            if (name.isBlank()) {
                name = parameter.getName();
            }
            String suffix = ValueConstants.DEFAULT_NONE.equals(query.defaultValue())
                    ? (query.required() ? "!" : "?") : "=" + query.defaultValue();
            return name + suffix + " " + type;
        }
        RequestBody body = parameter.getAnnotation(RequestBody.class);
        return body == null ? type : "body" + (body.required() ? "!" : "?") + " " + type;
    }

    private String describe(Type type, boolean input) {
        inspectFields(json.constructType(type), input);
        return type.getTypeName().replaceAll(PACKAGE_PREFIX, "");
    }

    private void inspectFields(JavaType type, boolean input) {
        if (type == null || !visited.add(input + ":" + type.toCanonical())) {
            return;
        }
        for (int i = 0; i < type.containedTypeCount(); i++) {
            inspectFields(type.containedType(i), input);
        }
        Class<?> raw = type.getRawClass();
        if (!raw.getPackageName().startsWith("com.smartledger.")) {
            return;
        }
        // 通用响应的实际类型参数已在路由签名中检查，公共字段仅记录一次。
        type = json.constructType(raw);
        var description = input ? json.getDeserializationConfig().introspect(type)
                : json.getSerializationConfig().introspect(type);
        List<String> fields = new ArrayList<>();
        for (BeanPropertyDefinition field : description.findProperties()) {
            if (input ? field.couldDeserialize() : field.couldSerialize()) {
                JavaType fieldType = field.getPrimaryType();
                fields.add(field.getName() + ":" + fieldType.toCanonical().replaceAll(PACKAGE_PREFIX, ""));
                inspectFields(fieldType, input);
            }
        }
        fields.sort(null);
        String name = raw.getName().substring(raw.getPackageName().length() + 1);
        schemas.add((input ? "IN " : "OUT ") + name + " " + String.join(", ", fields));
    }

    int controllerCount() {
        return controllers;
    }

    List<String> endpoints() {
        return endpoints;
    }

    List<String> fieldsAndCodes() {
        List<String> result = new ArrayList<>(schemas);
        for (ErrorCode error : ErrorCode.values()) {
            result.add("CODE " + error.name() + " " + error.getCode() + " " + error.getMessage());
        }
        return result;
    }
}
