package com.atp.module.execute.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 断言操作符定义，同时约束「哪些断言类型能配它」。
 *
 * <p>与前端 {@code utils/assertion.ts} 的 OPERATOR_META 保持同一份语义：
 * 新增操作符时两边同步修改，否则前端会配出后端不认识的组合。
 */
public enum AssertionOperator {

    EQ("eq", "等于", true, false, "status", "jsonPath", "header", "body", "time"),
    NOT_EQ("notEq", "不等于", true, false, "status", "jsonPath", "header", "body", "time"),
    CONTAINS("contains", "包含", true, false, "jsonPath", "header", "body"),
    NOT_CONTAINS("notContains", "不包含", true, false, "header", "body"),
    EXISTS("exists", "存在", false, false, "jsonPath", "header", "body"),
    NOT_EXISTS("notExists", "不存在", false, false, "jsonPath", "header", "body"),
    NOT_BLANK("notBlank", "非空白", false, false, "jsonPath", "header", "body"),
    GT("gt", "大于", true, false, "status", "jsonPath", "time"),
    GTE("gte", "大于等于", true, false, "status", "jsonPath", "time"),
    LT("lt", "小于", true, false, "status", "jsonPath", "time"),
    LTE("lte", "小于等于", true, false, "status", "jsonPath", "time"),
    BETWEEN("between", "介于", true, true, "status", "jsonPath", "time"),
    REGEX("regex", "匹配正则", true, false, "jsonPath", "header", "body"),
    IN("in", "属于", true, false, "jsonPath", "header"),
    NOT_IN("notIn", "不属于", true, false, "jsonPath", "header"),
    IS_NULL("isNull", "为空", false, false, "jsonPath"),
    IS_NOT_NULL("isNotNull", "不为空", false, false, "jsonPath"),
    VALID("valid", "符合结构", false, false, "schema");

    private final String code;
    private final String label;
    private final boolean needsExpected;
    private final boolean needsSecondExpected;
    private final Set<String> supportedTypes;

    AssertionOperator(String code, String label, boolean needsExpected,
                      boolean needsSecondExpected, String... supportedTypes) {
        this.code = code;
        this.label = label;
        this.needsExpected = needsExpected;
        this.needsSecondExpected = needsSecondExpected;
        this.supportedTypes = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(supportedTypes)));
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 是否需要 expected（exists / isNull 这类不看期望值） */
    public boolean needsExpected() {
        return needsExpected;
    }

    /** 是否需要 expected2（仅 between） */
    public boolean needsSecondExpected() {
        return needsSecondExpected;
    }

    /** 是否属于「强制数值语义」的操作符 */
    public boolean isNumeric() {
        return this == GT || this == GTE || this == LT || this == LTE || this == BETWEEN;
    }

    public boolean supports(String type) {
        return type != null && supportedTypes.contains(type);
    }

    /**
     * 按 code 匹配（忽略大小写）。缺省返回 {@link #EQ}，与改造前"operator 缺失按 eq 处理"一致；
     * 无法识别时返回 {@code null}，由调用方给出明确错误。
     */
    public static AssertionOperator of(String code) {
        if (code == null || code.isBlank()) {
            return EQ;
        }
        for (AssertionOperator op : values()) {
            if (op.code.equalsIgnoreCase(code.trim())) {
                return op;
            }
        }
        return null;
    }
}
