package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 看板「最近执行」列表项。
 * <p>字段刻意与报告中心的 ExecutionSummary 保持同名，前端可直接复用展示组件。
 */
@Data
public class DashboardRecentVO implements Serializable {

    private Long executionId;

    private Long planId;

    private String planName;

    private Long caseId;

    private String caseName;

    private Long envId;

    private String envName;

    /** MANUAL / SCHEDULED / CI / RETRY */
    private String triggerType;

    /** RUNNING / SUCCESS / FAILED */
    private String status;

    private LocalDateTime startTime;

    private Long durationMs;

    private Integer totalRounds;

    private Integer passedRounds;

    private Integer failedRounds;
}
