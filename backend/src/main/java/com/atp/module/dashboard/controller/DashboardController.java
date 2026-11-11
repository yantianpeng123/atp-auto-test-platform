package com.atp.module.dashboard.controller;

import com.atp.common.exception.BizException;
import com.atp.common.result.Result;
import com.atp.common.result.ResultCode;
import com.atp.module.dashboard.service.DashboardService;
import com.atp.module.dashboard.vo.DashboardDistributionVO;
import com.atp.module.dashboard.vo.DashboardRecentVO;
import com.atp.module.dashboard.vo.DashboardStatsVO;
import com.atp.module.dashboard.vo.DashboardSummaryVO;
import com.atp.module.dashboard.vo.DashboardTopFailedVO;
import com.atp.module.dashboard.vo.DashboardTrendVO;
import com.atp.security.ProjectAccessInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 工作台统计 + 图表看板接口（设计稿 §2.2）。
 *
 * <p>{@code /stats} 是全平台的历史卡片接口，仍在 RBAC 白名单内；
 * 其余 5 个看板接口已移出白名单，由 {@link ProjectAccessInterceptor}
 * 校验「当前用户是该项目成员」后才可访问，并按 {@code X-Project-Id} 做数据隔离。
 */
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    /** 获取工作台统计卡片数据（全平台聚合，兼容旧工作台首页） */
    @GetMapping("/stats")
    public Result<DashboardStatsVO> stats() {
        return Result.success(dashboardService.getStats());
    }

    /** KPI 概览：用例数 / 执行数 / 通过率 / 失败率 / 平均耗时 */
    @GetMapping("/summary")
    public Result<DashboardSummaryVO> summary(
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(required = false) Long envId,
            HttpServletRequest request) {
        return Result.success(dashboardService.getSummary(range, envId, projectIdOf(request)));
    }

    /** 按天趋势：执行次数 + 通过率 */
    @GetMapping("/trend")
    public Result<List<DashboardTrendVO>> trend(
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(required = false) Long envId,
            HttpServletRequest request) {
        return Result.success(dashboardService.getTrend(range, envId, projectIdOf(request)));
    }

    /** 分布：dim = env / plan / module */
    @GetMapping("/distribution")
    public Result<List<DashboardDistributionVO>> distribution(
            @RequestParam(defaultValue = "env") String dim,
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(required = false) Long envId,
            HttpServletRequest request) {
        return Result.success(dashboardService.getDistribution(dim, range, envId, projectIdOf(request)));
    }

    /** 失败次数最多的用例 TopN */
    @GetMapping("/topFailed")
    public Result<List<DashboardTopFailedVO>> topFailed(
            @RequestParam(defaultValue = "10") Integer limit,
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(required = false) Long envId,
            HttpServletRequest request) {
        return Result.success(dashboardService.getTopFailed(limit, range, envId, projectIdOf(request)));
    }

    /** 最近执行（含进行中），点击可跳转执行报告 */
    @GetMapping("/recent")
    public Result<List<DashboardRecentVO>> recent(
            @RequestParam(defaultValue = "10") Integer limit,
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(required = false) Long envId,
            HttpServletRequest request) {
        return Result.success(dashboardService.getRecent(limit, range, envId, projectIdOf(request)));
    }

    /**
     * 项目上下文：优先请求头，其次 query 参数，与拦截器 resolveProjectId 的规则保持一致。
     * 拦截器对非 ADMIN 已强制要求并校验过项目成员身份；全局 ADMIN 无上下文时返回 null，
     * Service 会退化为全平台视图。
     */
    private static Long projectIdOf(HttpServletRequest request) {
        String raw = request.getHeader(ProjectAccessInterceptor.HEADER_PROJECT_ID);
        if (raw == null || raw.isBlank()) {
            raw = request.getParameter("projectId");
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ResultCode.BAD_REQUEST, "非法的项目 ID：" + raw);
        }
    }
}
