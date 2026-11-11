package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 执行聚合的中间结果（Service 内部使用，不直接返回前端）。
 * <p>用 VO 而非 Map 接收，走项目已验证的 camelCase 别名 → 属性映射，
 * 避免不同 MySQL 驱动对 Map key 大小写处理不一致。
 */
@Data
public class DashboardExecutionAggVO implements Serializable {

    /** 区间内已完成执行总数 */
    private long execCount;

    private long successCount;

    private long failCount;

    /** 平均耗时（毫秒，ROUND 后取整） */
    private long avgDurationMs;
}
