package com.atp.module.execute.core;

import com.atp.module.execute.vo.AssertionResultVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 断言引擎行为验证。
 *
 * <p>重点覆盖三件事：存量语义不变（eq / exists）、新增能力正确（数值、区间、正则、加工、结构）、
 * 配置错误能被明确指出（类型不匹配、操作符与类型不兼容）。
 */
class AssertionEngineTest {

    private final AssertionEngine engine = new AssertionEngine(new SchemaValidator());

    private static Map<String, Object> assertion(String type, String path, String operator, String expected) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", type);
        if (path != null) {
            map.put("path", path);
        }
        if (operator != null) {
            map.put("operator", operator);
        }
        if (expected != null) {
            map.put("expected", expected);
        }
        return map;
    }

    private AssertionResultVO eval(Map<String, Object> assertion, String body) {
        return engine.evaluate(assertion, 200, Map.of("Content-Type", "application/json"), body, 1200);
    }

    // ==================== 存量语义 ====================

    @Test
    @DisplayName("状态码等值：与改造前一致")
    void statusEq() {
        AssertionResultVO result = eval(assertion("status", null, "eq", "200"), "{}");
        assertTrue(result.getPassed());
        assertEquals("200", result.getActual());
    }

    @Test
    @DisplayName("operator 缺失时按 eq 处理")
    void missingOperatorDefaultsToEq() {
        AssertionResultVO result = eval(assertion("status", null, null, "200"), "{}");
        assertTrue(result.getPassed());
    }

    @Test
    @DisplayName("exists 保留旧语义：空串视为不存在，空数组视为存在")
    void existsKeepsLegacySemantics() {
        assertFalse(eval(assertion("jsonPath", "$.note", "exists", null), "{\"note\":\"\"}").getPassed());
        assertTrue(eval(assertion("jsonPath", "$.note", "notExists", null), "{\"note\":\"\"}").getPassed());
        assertTrue(eval(assertion("jsonPath", "$.list", "exists", null), "{\"list\":[]}").getPassed());
    }

    @Test
    @DisplayName("isNotNull 只看 null，notBlank 要求非空白")
    void nullOperatorsAreDistinct() {
        assertTrue(eval(assertion("jsonPath", "$.note", "isNotNull", null), "{\"note\":\"\"}").getPassed());
        assertTrue(eval(assertion("jsonPath", "$.note", "isNull", null), "{\"note\":null}").getPassed());
        assertFalse(eval(assertion("jsonPath", "$.note", "notBlank", null), "{\"note\":\"   \"}").getPassed());
    }

    @Test
    @DisplayName("eq 保持字符串语义：99.9 与 99.90 不相等，但提示可按数值比较")
    void eqKeepsStringSemantics() {
        AssertionResultVO result = eval(assertion("jsonPath", "$.price", "eq", "99.90"), "{\"price\":99.9}");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("值类型设为 number"), result.getMessage());
    }

    @Test
    @DisplayName("valueType=number 时按数值相等")
    void eqWithNumberType() {
        Map<String, Object> assertion = assertion("jsonPath", "$.price", "eq", "99.90");
        assertion.put("valueType", "number");
        assertTrue(eval(assertion, "{\"price\":99.9}").getPassed());
    }

    // ==================== 数值能力 ====================

    @Test
    @DisplayName("数值比较按数值语义，10 > 9 成立")
    void numericGt() {
        assertTrue(eval(assertion("jsonPath", "$.price", "gt", "9"), "{\"price\":10}").getPassed());
    }

    @Test
    @DisplayName("gt 遇到非数字应失败并给出类型提示")
    void numericOnNonNumber() {
        AssertionResultVO result = eval(assertion("jsonPath", "$.name", "gt", "10"), "{\"name\":\"abc\"}");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("不是数字"), result.getMessage());
    }

    @Test
    @DisplayName("between 为闭区间")
    void betweenIsClosedInterval() {
        Map<String, Object> assertion = assertion("jsonPath", "$.age", "between", "18");
        assertion.put("expected2", "60");
        assertTrue(eval(assertion, "{\"age\":18}").getPassed());
        assertTrue(eval(assertion, "{\"age\":60}").getPassed());
        assertFalse(eval(assertion, "{\"age\":61}").getPassed());
    }

    @Test
    @DisplayName("时间断言使用执行耗时")
    void timeAssertion() {
        AssertionResultVO result = engine.evaluate(assertion("time", null, "lt", "2000"),
                200, Map.of(), "{}", 1200);
        assertTrue(result.getPassed());
        assertEquals("1200", result.getActual());
    }

    // ==================== 加工 ====================

    @Test
    @DisplayName("transform=length 先取长度再比较")
    void transformLength() {
        Map<String, Object> assertion = assertion("jsonPath", "$.items", "gt", "0");
        assertion.put("transform", "length");
        AssertionResultVO result = eval(assertion, "{\"items\":[1,2,3]}");
        assertTrue(result.getPassed());
        assertEquals("3", result.getActual());
    }

    @Test
    @DisplayName("transform=index 返回子串首次出现的下标")
    void transformIndex() {
        Map<String, Object> assertion = assertion("jsonPath", "$.url", "gte", "0");
        assertion.put("transform", "index");
        assertion.put("transformArg", "/api");
        AssertionResultVO result = eval(assertion, "{\"url\":\"https://x/api/v1\"}");
        assertTrue(result.getPassed());
        assertEquals("9", result.getActual());
    }

    @Test
    @DisplayName("路径取不到值时不被静默当作 0")
    void transformOnMissingValue() {
        Map<String, Object> assertion = assertion("jsonPath", "$.missing", "gt", "0");
        assertion.put("transform", "length");
        AssertionResultVO result = eval(assertion, "{\"items\":[]}");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("未取到值"), result.getMessage());
    }

    // ==================== 文本与枚举 ====================

    @Test
    @DisplayName("regex 需匹配整个值")
    void regexMatchesWholeValue() {
        assertTrue(eval(assertion("jsonPath", "$.phone", "regex", "^1\\d{10}$"),
                "{\"phone\":\"13800138000\"}").getPassed());
        assertFalse(eval(assertion("jsonPath", "$.phone", "regex", "\\d{5}"),
                "{\"phone\":\"13800138000\"}").getPassed());
    }

    @Test
    @DisplayName("in / notIn 按逗号分隔枚举匹配")
    void enumMatch() {
        assertTrue(eval(assertion("jsonPath", "$.status", "in", "1,2,3"), "{\"status\":2}").getPassed());
        assertFalse(eval(assertion("jsonPath", "$.status", "notIn", "1,2,3"), "{\"status\":2}").getPassed());
    }

    @Test
    @DisplayName("header + exists 可用于判断响应头是否存在")
    void headerExists() {
        assertTrue(eval(assertion("header", "Content-Type", "exists", null), "").getPassed());
        assertFalse(eval(assertion("header", "X-Trace", "exists", null), "").getPassed());
    }

    // ==================== 结构校验 ====================

    @Test
    @DisplayName("schema 校验能定位到缺失字段")
    void schemaValidatesStructure() {
        Map<String, Object> assertion = new LinkedHashMap<>();
        assertion.put("type", "schema");
        assertion.put("schema", "{\"type\":\"object\",\"required\":[\"code\",\"data\"]}");

        AssertionResultVO passed = eval(assertion, "{\"code\":0,\"data\":{}}");
        assertTrue(passed.getPassed(), passed.getMessage());

        AssertionResultVO failed = eval(assertion, "{\"code\":0}");
        assertFalse(failed.getPassed());
        assertTrue(failed.getMessage().contains("data"), failed.getMessage());
    }

    @Test
    @DisplayName("schema 文本非法时区分「Schema 错误」与「响应不符合」")
    void schemaSyntaxError() {
        Map<String, Object> assertion = new LinkedHashMap<>();
        assertion.put("type", "schema");
        assertion.put("schema", "{ not a valid schema");
        AssertionResultVO result = eval(assertion, "{\"code\":0}");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("Schema 本身不合法"), result.getMessage());
    }

    // ==================== 配置错误 ====================

    @Test
    @DisplayName("操作符与类型不兼容时明确报错")
    void unsupportedCombination() {
        AssertionResultVO result = eval(assertion("header", "Content-Type", "gt", "1"), "");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("不支持"), result.getMessage());
    }

    @Test
    @DisplayName("jsonPath 缺路径时给出明确提示，而非静默失败")
    void jsonPathWithoutPath() {
        AssertionResultVO result = eval(assertion("jsonPath", null, "eq", "1"), "{}");
        assertFalse(result.getPassed());
        assertTrue(result.getMessage().contains("JSONPath"), result.getMessage());
    }
}
