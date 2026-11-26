package com.atp.module.execute.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JSON Schema（Draft 7）结构校验。
 *
 * <p>这是全项目唯一接触 json-schema-validator 的类：换实现或去掉依赖只改这里。
 * Schema 编译开销较大，按文本摘要缓存；缓存命中率在「同一用例反复执行」场景下很高。
 */
@Component
public class SchemaValidator {

    /** Schema 文本上限，保存端与本类双重把关 */
    private static final int MAX_SCHEMA_LENGTH = 64 * 1024;
    /** 响应体上限，避免超大报文把执行线程拖住 */
    private static final long MAX_BODY_LENGTH = 5L * 1024 * 1024;
    /** 失败时最多展示的错误条数 */
    private static final int MAX_ERRORS = 3;
    private static final int CACHE_CAPACITY = 200;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);
    private static final Pattern SCHEMA_DECLARATION =
            Pattern.compile("\"\\$schema\"\\s*:\\s*\"([^\"]+)\"");

    private final Map<String, JsonSchema> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, JsonSchema> eldest) {
                    return size() > CACHE_CAPACITY;
                }
            });

    /** 校验结果：actual 存摘要而非整段报文，避免报告单元格被长文本撑爆 */
    public record Result(boolean passed, String actual, String message) {
    }

    /**
     * @param schemaText Schema 文本
     * @param body       响应体原文
     * @param path       可选 JSONPath，填了只校验该子节点
     */
    public Result validate(String schemaText, String body, String path) {
        if (schemaText == null || schemaText.isBlank()) {
            return new Result(false, null, "断言失败：未配置 Schema 内容");
        }
        if (schemaText.length() > MAX_SCHEMA_LENGTH) {
            return new Result(false, null, "断言失败：Schema 文本超过 64KB 上限");
        }
        if (body == null || body.isBlank()) {
            return new Result(false, null, "断言失败：响应体为空，无法做结构校验");
        }
        if (body.length() > MAX_BODY_LENGTH) {
            return new Result(false, null, "断言失败：响应体超过 5MB，跳过结构校验");
        }

        String target = body;
        if (path != null && !path.isBlank()) {
            try {
                Object node = JsonPath.read(body, path);
                if (node == null) {
                    return new Result(false, null, "断言失败：路径 " + path + " 未取到节点");
                }
                target = MAPPER.writeValueAsString(node);
            } catch (Exception e) {
                return new Result(false, null, "断言失败：路径 " + path + " 未取到节点");
            }
        }

        JsonNode node;
        try {
            node = MAPPER.readTree(target);
        } catch (Exception e) {
            return new Result(false, null, "断言失败：响应体不是合法 JSON，无法做结构校验");
        }

        JsonSchema schema;
        try {
            schema = compile(schemaText);
        } catch (Exception e) {
            return new Result(false, null, "断言失败：Schema 本身不合法 —— " + brief(e.getMessage()));
        }

        Set<ValidationMessage> errors;
        try {
            errors = schema.validate(node);
        } catch (Exception e) {
            return new Result(false, null, "断言失败：结构校验执行异常 —— " + brief(e.getMessage()));
        }

        if (errors == null || errors.isEmpty()) {
            return new Result(true, "OK", withDraftHint(schemaText, "结构校验通过"));
        }

        List<ValidationMessage> list = new ArrayList<>(errors);
        List<String> shown = new ArrayList<>();
        String firstPath = null;
        for (int i = 0; i < list.size() && i < MAX_ERRORS; i++) {
            ValidationMessage message = list.get(i);
            if (i == 0) {
                firstPath = message.getPath();
            }
            shown.add(message.getMessage());
        }
        StringBuilder sb = new StringBuilder(String.join("; ", shown));
        if (list.size() > MAX_ERRORS) {
            sb.append("（共 ").append(list.size()).append(" 处不符合）");
        }
        return new Result(false, firstPath == null ? "不符合" : firstPath, "断言失败：" + sb);
    }

    private JsonSchema compile(String schemaText) {
        String key = digest(schemaText);
        JsonSchema cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        JsonSchema compiled = FACTORY.getSchema(schemaText);
        cache.put(key, compiled);
        return compiled;
    }

    /** Schema 声明了非 Draft 7 时补一句提示，避免用户以为按 2020-12 校验了 */
    private String withDraftHint(String schemaText, String message) {
        Matcher m = SCHEMA_DECLARATION.matcher(schemaText);
        if (m.find()) {
            String declared = m.group(1);
            if (!declared.contains("draft-07")) {
                return message + "（Schema 声明为 " + declared + "，本平台按 Draft 7 校验）";
            }
        }
        return message;
    }

    private String digest(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode()) + "-" + text.length();
        }
    }

    private String brief(String message) {
        if (message == null) {
            return "未知错误";
        }
        String oneLine = message.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 300 ? oneLine.substring(0, 300) + "..." : oneLine;
    }
}
