package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 看板概览 KPI。
 * <p>与设计稿 §2.2 的 /api/dashboard/summary 返回对齐。
 */
@Data
public class DashboardSummaryVO implements Serializable {

    /** 当前项目用例总数（不受时间范围影响；无项目上下文时为全平台） */
    private long caseCount;

    /** 区间内已完成的执行次数（SUCCESS + FAILED，排除 RUNNING） */
    private long execCount;

    /** 通过率（百分比，1 位小数） */
    private double passRate;

    /** 失败率（百分比，1 位小数） */
    private double failRate;

    /** 平均执行耗时（毫秒，向下取整） */
    private long avgDurationMs;
}
