package com.atp.module.execute.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 调试运行记录摘要（列表用，不含 JSON 快照，避免一次拉回大量报文）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DebugRunSummaryVO {

    /** 调试记录 ID —— 注意不是 executionId，禁止拿去查执行报告 */
    private Long debugRunId;

    private Long caseId;

    private String caseName;

    private Long envId;

    private String envName;

    /** SUCCESS / FAILED */
    private String status;

    private Integer totalRounds;
    private Integer totalSteps;
    private Integer passedSteps;
    private Integer failedSteps;

    private Long durationMs;

    /** 步骤定义指纹：相同代表两次调试用的是同一版草稿 */
    private String draftHash;

    private LocalDateTime createTime;
}
