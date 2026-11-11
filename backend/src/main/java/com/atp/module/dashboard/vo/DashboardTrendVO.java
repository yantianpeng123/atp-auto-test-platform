package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 趋势：按天聚合的执行量与通过率。
 */
@Data
public class DashboardTrendVO implements Serializable {

    /** 日期 yyyy-MM-dd（SQL 侧 DATE_FORMAT 固定格式，避免驱动时区差异） */
    private String date;

    /** 当天已完成执行次数 */
    private long execCount;

    /** 当天通过率（百分比，1 位小数） */
    private double passRate;
}
