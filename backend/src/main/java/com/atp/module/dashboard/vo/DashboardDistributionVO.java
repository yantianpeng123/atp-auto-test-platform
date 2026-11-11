package com.atp.module.dashboard.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 看板分布：饼图的 name/value 对（dim=env / plan / module）。
 */
@Data
public class DashboardDistributionVO implements Serializable {

    private String name;

    private long value;
}
