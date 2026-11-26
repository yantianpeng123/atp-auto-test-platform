package com.atp.module.execute.core;

import com.atp.module.execute.vo.AssertionResultVO;
import com.jayway.jsonpath.JsonPath;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 断言引擎：负责「按类型取值 → 加工 → 比较 → 组装结果」的编排。
 *
 * <p>断言类型：status / jsonPath / header / body / time / schema。
 * 具体比较逻辑在 {@link ValueComparator}，结构校验在 {@link SchemaValidator}，
 * 本类只做分派，保持可读。
 */
@Component
public class AssertionEngine {

    private final ValueComparator comparator = new ValueComparator();
    private final SchemaValidator schemaValidator;

    public AssertionEngine(SchemaValidator schemaValidator) {
        this.schemaValidator = schemaValidator;
    }

    public AssertionResultVO evaluate(Map<String, Object> assertion, int statusCode,
                                      Map<String, String> respHeaders, String respBody, long durationMs) {
        String type = str(assertion.get("type"));
        String path = str(assertion.get("path"));
        String operatorCode = str(assertion.get("operator"));
        String expected = str(assertion.get("expected"));

        AssertionResultVO.AssertionResultVOBuilder builder = AssertionResultVO.builder()
                .type(type)
                .path(path)
                .label(str(assertion.get("label")))
                .operator(operatorCode == null || operatorCode.isBlank() ? "eq" : operatorCode)
                .expected(expected);

        if (type == null || type.isBlank()) {
            return fail(builder, "未知断言类型：（空）");
        }
        if ("schema".equals(type)) {
            return evaluateSchema(builder, assertion, respBody, path);
        }

        AssertionOperator op = AssertionOperator.of(operatorCode);
        if (op == null) {
            return fail(builder, "未知的操作符：" + operatorCode);
        }
        if (!op.supports(type)) {
            return fail(builder, "断言类型「" + type + "」不支持操作符「" + op.getCode() + "」");
        }

        Object raw = switch (type) {
            case "status" -> statusCode;
            case "time" -> durationMs;
            case "header" -> respHeaders == null ? null : respHeaders.get(path);
            case "jsonPath" -> {
                if (path == null || path.isBlank()) {
                    yield null;
                }
                yield readJsonPathValue(respBody, path);
            }
            case "body" -> respBody;
            default -> null;
        };

        if ("jsonPath".equals(type) && (path == null || path.isBlank())) {
            return fail(builder, "未配置 JSONPath 表达式");
        }
        if ("header".equals(type) && (path == null || path.isBlank())) {
            return fail(builder, "未配置响应头名称");
        }

        Object transformed;
        try {
            transformed = comparator.applyTransform(raw, str(assertion.get("transform")),
                    str(assertion.get("transformArg")));
        } catch (ValueComparator.TransformException e) {
            return fail(builder, e.getMessage());
        }

        ValueComparator.Result result = comparator.compare(transformed, op, expected,
                str(assertion.get("expected2")), str(assertion.get("valueType")));

        // body 类型不落实际值：整段报文会把结果表撑爆，与改造前保持一致
        String storedActual = "body".equals(type) ? null : stringify(transformed);
        String messageActual = "body".equals(type) ? brief(respBody) : storedActual;

        return finish(builder, storedActual, messageActual, op, expected, result);
    }

    private AssertionResultVO evaluateSchema(AssertionResultVO.AssertionResultVOBuilder builder,
                                             Map<String, Object> assertion, String respBody, String path) {
        String schemaText = str(assertion.get("schema"));
        if (schemaText == null || schemaText.isBlank()) {
            // 兼容把 Schema 写在 expected 里的配置
            schemaText = str(assertion.get("expected"));
        }
        builder.operator(AssertionOperator.VALID.getCode()).expected(schemaText);
        SchemaValidator.Result result = schemaValidator.validate(schemaText, respBody, path);
        return builder.actual(result.actual()).passed(result.passed()).message(result.message()).build();
    }

    private AssertionResultVO finish(AssertionResultVO.AssertionResultVOBuilder builder, String storedActual,
                                     String messageActual, AssertionOperator op, String expected,
                                     ValueComparator.Result result) {
        builder.actual(storedActual).passed(result.passed());
        if (result.passed()) {
            builder.message("断言通过");
            return builder.build();
        }
        String base = op.needsExpected()
                ? "断言失败：期望 " + display(expected) + "，实际 " + display(messageActual)
                : "断言失败：实际 " + display(messageActual);
        builder.message(result.message() == null ? base : base + "（" + result.message() + "）");
        return builder.build();
    }

    private AssertionResultVO fail(AssertionResultVO.AssertionResultVOBuilder builder, String message) {
        return builder.actual(null).passed(false).message(message).build();
    }

    private Object readJsonPathValue(String body, String path) {
        if (body == null || path == null || path.isBlank()) {
            return null;
        }
        try {
            return JsonPath.read(body, path);
        } catch (Exception e) {
            return null;
        }
    }

    private String stringify(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.math.BigDecimal bd) {
            return bd.toPlainString();
        }
        return String.valueOf(value);
    }

    private String display(String text) {
        if (text == null) {
            return "<空>";
        }
        return text.isEmpty() ? "<空串>" : text;
    }

    /** 响应体只保留前 200 字符用于提示，完整内容看报告里的响应体 */
    private String brief(String text) {
        if (text == null) {
            return null;
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 200 ? oneLine.substring(0, 200) + "..." : oneLine;
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
