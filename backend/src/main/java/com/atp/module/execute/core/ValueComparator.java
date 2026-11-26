package com.atp.module.execute.core;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 断言值的「加工 + 比较」。
 *
 * <p>不感知断言类型（status / header / jsonPath ...），只接收一个已经取到的原始值：
 * 先按 {@code transform} 变换一次，再按操作符比较。保持无状态，可安全复用。
 */
public class ValueComparator {

    /** 比较结果：通过与否 + 失败原因（通过时为 null） */
    public record Result(boolean passed, String message) {
        public static Result pass() {
            return new Result(true, null);
        }

        public static Result fail(String message) {
            return new Result(false, message);
        }
    }

    /** 取值无法加工（路径未取到、类型不支持），由引擎转成对用户可读的失败文案 */
    public static class TransformException extends RuntimeException {
        public TransformException(String message) {
            super(message);
        }
    }

    // ==================== 加工 ====================

    /**
     * 对原始值做一次变换。{@code none} 原样返回。
     *
     * @throws TransformException 值为 null 或类型不支持该变换
     */
    public Object applyTransform(Object actual, String transform, String transformArg) {
        String t = (transform == null || transform.isBlank()) ? "none" : transform.trim();
        if ("none".equals(t)) {
            return actual;
        }
        if (actual == null) {
            throw new TransformException("取值表达式未取到值，无法做「" + t + "」加工");
        }
        return switch (t) {
            case "length" -> lengthOf(actual);
            case "index" -> {
                String source = stringify(actual);
                String sub = transformArg == null ? "" : transformArg;
                yield sub.isEmpty() ? 0 : source.indexOf(sub);
            }
            case "first" -> firstOf(actual);
            default -> throw new TransformException("未知的加工方式：" + t);
        };
    }

    private Object lengthOf(Object actual) {
        if (actual instanceof Collection<?> c) {
            return c.size();
        }
        if (actual instanceof Map<?, ?> m) {
            return m.size();
        }
        if (actual instanceof CharSequence s) {
            return s.length();
        }
        if (actual instanceof Object[] arr) {
            return arr.length;
        }
        throw new TransformException("当前值不是数组/对象/文本，无法取长度");
    }

    private Object firstOf(Object actual) {
        if (actual instanceof List<?> list) {
            return list.isEmpty() ? null : list.get(0);
        }
        if (actual instanceof Object[] arr) {
            return arr.length == 0 ? null : arr[0];
        }
        throw new TransformException("当前值不是数组，无法取首元素");
    }

    // ==================== 比较 ====================

    public Result compare(Object actual, AssertionOperator op, String expected, String expected2, String valueType) {
        return switch (op) {
            case EXISTS -> bool(exists(actual));
            case NOT_EXISTS -> bool(!exists(actual));
            case NOT_BLANK -> bool(notBlank(actual));
            case IS_NULL -> bool(actual == null);
            case IS_NOT_NULL -> bool(actual != null);
            case EQ -> equality(actual, expected, valueType);
            case NOT_EQ -> negate(equality(actual, expected, valueType));
            case CONTAINS -> bool(contains(actual, expected));
            case NOT_CONTAINS -> bool(!contains(actual, expected));
            case REGEX -> regex(actual, expected);
            case IN -> enumerate(actual, expected, false);
            case NOT_IN -> enumerate(actual, expected, true);
            case GT, GTE, LT, LTE -> numeric(actual, op, expected);
            case BETWEEN -> between(actual, expected, expected2);
            // valid 由 SchemaValidator 处理，走到这里说明配置异常
            case VALID -> Result.fail("结构校验应走 schema 分支");
        };
    }

    private Result bool(boolean passed) {
        return new Result(passed, null);
    }

    private Result negate(Result r) {
        if (r.passed()) {
            return Result.fail("该值本不应与期望值相等");
        }
        return Result.pass();
    }

    private Result equality(Object actual, String expected, String valueType) {
        String type = (valueType == null || valueType.isBlank()) ? "auto" : valueType.trim();
        String actualText = actual == null ? null : stringify(actual);

        if ("number".equals(type)) {
            BigDecimal a = toDecimal(actualText);
            BigDecimal b = toDecimal(expected);
            if (a == null || b == null) {
                return Result.fail("按数值比较但无法转成数字：实际 " + display(actualText)
                        + "，期望 " + display(expected));
            }
            return new Result(a.compareTo(b) == 0, null);
        }
        if ("boolean".equals(type)) {
            Boolean a = toBoolean(actualText);
            Boolean b = toBoolean(expected);
            if (a == null || b == null) {
                return Result.fail("按布尔比较但无法转成 true/false：实际 " + display(actualText)
                        + "，期望 " + display(expected));
            }
            return new Result(a.equals(b), null);
        }

        // auto / string / json 一律字符串比较，与改造前 expected.equals(actual) 完全一致
        boolean passed = expected != null && expected.equals(actualText);
        if (!passed && "auto".equals(type)) {
            BigDecimal a = toDecimal(actualText);
            BigDecimal b = toDecimal(expected);
            if (a != null && b != null && a.compareTo(b) == 0) {
                // 只提示不改判：避免「001 与 1」这类语义不同的值被误判为相等
                return Result.fail("字符串不相等（数值相同，如需按数值相等请把值类型设为 number）");
            }
        }
        return new Result(passed, null);
    }

    private Result numeric(Object actual, AssertionOperator op, String expected) {
        BigDecimal a = toDecimal(actual == null ? null : stringify(actual));
        BigDecimal b = toDecimal(expected);
        if (a == null) {
            return Result.fail("实际值不是数字：" + display(actual == null ? null : stringify(actual)));
        }
        if (b == null) {
            return Result.fail("期望值不是数字：" + display(expected));
        }
        int c = a.compareTo(b);
        boolean passed = switch (op) {
            case GT -> c > 0;
            case GTE -> c >= 0;
            case LT -> c < 0;
            case LTE -> c <= 0;
            default -> false;
        };
        if (passed) {
            return Result.pass();
        }
        return Result.fail("数值比较不成立：" + a.toPlainString()
                + " 实际并不满足「" + symbol(op) + " " + b.toPlainString() + "」");
    }

    private Result between(Object actual, String expected, String expected2) {
        BigDecimal a = toDecimal(actual == null ? null : stringify(actual));
        if (a == null) {
            return Result.fail("实际值不是数字：" + display(actual == null ? null : stringify(actual)));
        }
        BigDecimal low = toDecimal(expected);
        BigDecimal high = toDecimal(expected2);
        if (low == null || high == null) {
            return Result.fail("区间上下限必须是数字：下限 " + display(expected) + "，上限 " + display(expected2));
        }
        if (low.compareTo(high) > 0) {
            return Result.fail("区间下限大于上限：" + low.toPlainString() + " > " + high.toPlainString());
        }
        boolean passed = a.compareTo(low) >= 0 && a.compareTo(high) <= 0;
        return new Result(passed, passed ? null
                : "实际值 " + a.toPlainString() + " 不在闭区间 [" + low.toPlainString() + ", " + high.toPlainString() + "] 内");
    }

    private Result regex(Object actual, String expected) {
        if (expected == null || expected.isEmpty()) {
            return Result.fail("未配置正则表达式");
        }
        String text = stringify(actual);
        if (text == null) {
            return Result.fail("实际值为空，无法匹配正则");
        }
        try {
            boolean passed = Pattern.compile(expected).matcher(text).matches();
            if (passed) {
                return Result.pass();
            }
            return Result.fail("正则需匹配整个值；只想匹配其中一段时请用 .* 包裹，例如 .*" + expected + ".*");
        } catch (PatternSyntaxException e) {
            return Result.fail("正则表达式不合法：" + e.getDescription());
        }
    }

    private Result enumerate(Object actual, String expected, boolean negate) {
        if (expected == null || expected.isBlank()) {
            return Result.fail("未配置枚举值（用英文逗号分隔）");
        }
        String text = stringify(actual);
        boolean hit = false;
        for (String item : expected.split(",")) {
            if (item.trim().equals(text)) {
                hit = true;
                break;
            }
        }
        boolean passed = negate != hit;
        return new Result(passed, passed ? null : "实际值 " + display(text)
                + (negate ? " 出现在" : " 不在") + "枚举 [" + expected + "] 中");
    }

    // ==================== 辅助 ====================

    private boolean exists(Object actual) {
        if (actual == null) {
            return false;
        }
        if (actual instanceof CharSequence s) {
            return s.length() > 0;
        }
        return true;
    }

    private boolean notBlank(Object actual) {
        return actual != null && !stringify(actual).isBlank();
    }

    private boolean contains(Object actual, String expected) {
        String text = stringify(actual);
        return text != null && expected != null && text.contains(expected);
    }

    private BigDecimal toDecimal(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Boolean toBoolean(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        if ("true".equalsIgnoreCase(t)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(t)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * 转成展示/比较用文本。仅对 BigDecimal 做 toPlainString，
     * 其余沿用 {@code String.valueOf}，保证与改造前的 actual 文本完全一致。
     */
    private String stringify(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal bd) {
            return bd.toPlainString();
        }
        return String.valueOf(value);
    }

    private String display(String text) {
        return text == null ? "<空>" : (text.isEmpty() ? "<空串>" : text);
    }

    private String symbol(AssertionOperator op) {
        return switch (op) {
            case GT -> ">";
            case GTE -> ">=";
            case LT -> "<";
            case LTE -> "<=";
            default -> "?";
        };
    }
}
