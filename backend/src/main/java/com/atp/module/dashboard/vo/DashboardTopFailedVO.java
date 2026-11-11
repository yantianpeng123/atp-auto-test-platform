package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 看板失败用例 TopN（按 case_id 聚合 FAILED 执行次数）。
 */
@Data
public class DashboardTopFailedVO implements Serializable {

    private Long caseId;

    private String caseName;

    private long failCount;
}
