package com.atp.module.dashboard.service;

import com.atp.module.dashboard.vo.DashboardDistributionVO;
import com.atp.module.dashboard.vo.DashboardRecentVO;
import com.atp.module.dashboard.vo.DashboardStatsVO;
import com.atp.module.dashboard.vo.DashboardSummaryVO;
import com.atp.module.dashboard.vo.DashboardTopFailedVO;
import com.atp.module.dashboard.vo.DashboardTrendVO;
import com.atp.module.execute.entity.Execution;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 工作台 / 统计看板服务。
 *
 * <p>继承 MyBatis-Plus 的 {@link IService}，与
 * {@code DashboardServiceImpl extends ServiceImpl<DashboardMapper, Execution>} 配套：
 * 实现类可直接使用父类注入的 {@code baseMapper} 执行聚合查询，
 * 本接口只额外声明看板专用的统计方法。
 */
public interface DashboardService extends IService<Execution> {

    /**
     * 工作台统计卡片数据（全平台聚合，历史接口，保持兼容）。
     */
    DashboardStatsVO getStats();

    /**
     * 看板 KPI 概览。
     *
     * @param range     时间范围，7d / 30d / 90d（最多 90 天）
     * @param envId     环境过滤，null 表示全部
     * @param projectId 项目过滤，null 表示全平台（仅全局 ADMIN 无项目上下文时出现）
     */
    DashboardSummaryVO getSummary(String range, Long envId, Long projectId);

    /** 按天趋势（执行次数 + 通过率） */
    List<DashboardTrendVO> getTrend(String range, Long envId, Long projectId);

    /** 分布：dim = env / plan / module */
    List<DashboardDistributionVO> getDistribution(String dim, String range, Long envId, Long projectId);

    /** 失败用例 TopN */
    List<DashboardTopFailedVO> getTopFailed(Integer limit, String range, Long envId, Long projectId);

    /** 最近执行（含 RUNNING） */
    List<DashboardRecentVO> getRecent(Integer limit, String range, Long envId, Long projectId);
}
