package com.atp.module.execute.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 执行报告「精确重试」入参。
 *
 * <p>mode=FAILED 重跑本次执行里所有未通过的步骤；mode=STEP 只重跑
 * roundIndex / stepIndex 指定的单个步骤。未被重跑的步骤沿用原报告结果，
 * 并恢复它们写入变量池的值，保证后续步骤的 {@code ${var}} 依赖链仍然可用。
 */
@Data
public class ExecutionRetryRequest {

    /** 重试模式：FAILED（全部失败步骤）/ STEP（指定单个步骤） */
    @NotBlank(message = "重试模式不能为空")
    private String mode;

    /** 轮次（从 1 起）；mode=STEP 时必填 */
    private Integer roundIndex;

    /** 步骤序号（从 0 起，对应报告里该轮步骤数组下标）；mode=STEP 时必填 */
    private Integer stepIndex;
}
