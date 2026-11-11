package com.atp.module.execute.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 用例执行汇总结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CaseExecuteVO {

    private Long caseId;

    /** 正式执行落库后的执行记录 ID（调试执行 / 组件调试为 null），前端据此跳转新报告 */
    private Long executionId;

    private String caseName;

    private Long envId;

    private Integer totalRounds;

    private Integer passedRounds;

    private Integer failedRounds;

    /** SUCCESS / FAILED */
    private String status;

    private Long durationMs;

    private List<RoundExecuteVO> rounds;
}
