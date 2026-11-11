package com.atp.module.dashboard.service.impl;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.module.base.entity.ApplicationModule;
import com.atp.module.base.mapper.ApplicationModuleMapper;
import com.atp.module.dashboard.mapper.DashboardMapper;
import com.atp.module.dashboard.service.DashboardService;
import com.atp.module.dashboard.vo.DashboardDistributionVO;
import com.atp.module.dashboard.vo.DashboardExecutionAggVO;
import com.atp.module.dashboard.vo.DashboardRecentVO;
import com.atp.module.dashboard.vo.DashboardStatsVO;
import com.atp.module.dashboard.vo.DashboardSummaryVO;
import com.atp.module.dashboard.vo.DashboardTopFailedVO;
import com.atp.module.dashboard.vo.DashboardTrendVO;
import com.atp.module.execute.entity.Execution;
import com.atp.module.plan.entity.TestPlan;
import com.atp.module.plan.mapper.TestPlanMapper;
import com.atp.module.project.mapper.ProjectMapper;
import com.atp.module.testcase.entity.TestCase;
import com.atp.module.testcase.mapper.TestCaseMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 工作台统计 + 图表看板服务实现（MyBatis-Plus 通用 Service 写法）。
 *
 * <p>继承 {@link ServiceImpl}，父类按泛型注入 {@code baseMapper}（{@link DashboardMapper}），
 * 全部查询用 {@link QueryWrapper} 构造：单表 GROUP BY 聚合走
 * {@code baseMapper.selectMaps}，明细走 {@code selectList}，名称通过
 * {@code selectBatchIds} 批量补齐，不写任何自定义 SQL。
 *
 * <p>{@link #getStats()} 是全平台聚合（历史工作台卡片，无项目过滤）。
 * 其余看板接口按 {@code projectId} 过滤：项目上下文由
 * {@code ProjectAccessInterceptor} 强制校验成员身份后从 {@code X-Project-Id} 传入，
 * 普通成员无法传入他人项目 ID；仅全局 ADMIN 在无项目上下文时会退化为全平台视图。
 */
@Service
@RequiredArgsConstructor
public class DashboardServiceImpl extends ServiceImpl<DashboardMapper, Execution>
        implements DashboardService {

    /** 实时 GROUP BY 的性能护栏：最多回溯 90 天 */
    private static final int MAX_RANGE_DAYS = 90;
    private static final int DEFAULT_RANGE_DAYS = 30;
    private static final int MAX_LIMIT = 50;
    private static final int DEFAULT_LIMIT = 10;
    private static final String NO_PLAN = "手动执行";
    private static final String NO_MODULE = "未分类";

    private final ProjectMapper projectMapper;
    private final TestCaseMapper testCaseMapper;
    private final TestPlanMapper testPlanMapper;
    private final ApplicationModuleMapper applicationModuleMapper;
    // tb_execution 的查询统一走父类注入的 baseMapper（DashboardMapper）

    @Override
    public DashboardStatsVO getStats() {
        DashboardStatsVO vo = new DashboardStatsVO();

        // 项目总数 / 用例总数：逻辑删除由 @TableLogic 自动附加 deleted=0
        vo.setProjectCount(projectMapper.selectCount(new QueryWrapper<>()));
        vo.setCaseCount(testCaseMapper.selectCount(new QueryWrapper<>()));

        // 本月执行：create_time >= 当月1号 00:00:00
        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        vo.setMonthExecutionCount(
                baseMapper.selectCount(new QueryWrapper<Execution>().ge("create_time", monthStart))
        );

        // 通过率：SUCCESS ÷ (SUCCESS + FAILED)，排除 RUNNING 等中间态
        long finished = baseMapper.selectCount(
                new QueryWrapper<Execution>().in("status", "SUCCESS", "FAILED")
        );
        long success = baseMapper.selectCount(
                new QueryWrapper<Execution>().eq("status", "SUCCESS")
        );
        vo.setPassRate(percent(success, finished));
        return vo;
    }

    @Override
    public DashboardSummaryVO getSummary(String range, Long envId, Long projectId) {
        DashboardSummaryVO vo = new DashboardSummaryVO();

        QueryWrapper<TestCase> cq = new QueryWrapper<>();
        if (projectId != null) {
            cq.eq("project_id", projectId);
        }
        vo.setCaseCount(testCaseMapper.selectCount(cq));

        DashboardExecutionAggVO agg = selectExecutionAgg(finishedQuery(range, envId, projectId));
        long success = agg.getSuccessCount();
        long failed = agg.getFailCount();
        vo.setExecCount(agg.getExecCount());
        vo.setPassRate(percent(success, success + failed));
        vo.setFailRate(percent(failed, success + failed));
        vo.setAvgDurationMs(agg.getAvgDurationMs());
        return vo;
    }

    @Override
    public List<DashboardTrendVO> getTrend(String range, Long envId, Long projectId) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(
                finishedQuery(range, envId, projectId)
                        .select("DATE_FORMAT(COALESCE(start_time, create_time), '%Y-%m-%d') AS biz_date",
                                "COUNT(*) AS execCount",
                                "ROUND(100.0 * SUM(CASE WHEN status = 'SUCCESS' THEN 1 ELSE 0 END)"
                                        + " / NULLIF(COUNT(*), 0), 1) AS passRate")
                        .groupBy("biz_date")
                        .orderByAsc("biz_date"));

        List<DashboardTrendVO> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            DashboardTrendVO vo = new DashboardTrendVO();
            vo.setDate(strVal(row, "biz_date"));
            vo.setExecCount(longVal(row, "execCount"));
            vo.setPassRate(doubleVal(row, "passRate"));
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<DashboardDistributionVO> getDistribution(String dim, String range,
                                                         Long envId, Long projectId) {
        String d = (dim == null || dim.isBlank()) ? "env" : dim.trim().toLowerCase(Locale.ROOT);
        return switch (d) {
            case "env" -> distributionByEnv(range, envId, projectId);
            case "plan" -> distributionByPlan(range, envId, projectId);
            case "module" -> distributionByModule(range, envId, projectId);
            default -> throw new BizException(ResultCode.BAD_REQUEST, "dim 仅支持 env / plan / module");
        };
    }

    @Override
    public List<DashboardTopFailedVO> getTopFailed(Integer limit, String range,
                                                    Long envId, Long projectId) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(
                baseQuery(range, envId, projectId)
                        .eq("status", "FAILED")
                        .isNotNull("case_id")
                        .select("case_id AS caseId",
                                "COALESCE(MAX(case_name), CONCAT('用例#', case_id)) AS caseName",
                                "COUNT(*) AS failCount")
                        .groupBy("case_id")
                        .orderByDesc("failCount")
                        .last("LIMIT " + clampLimit(limit)));

        List<DashboardTopFailedVO> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            DashboardTopFailedVO vo = new DashboardTopFailedVO();
            vo.setCaseId(longOrNull(row, "caseId"));
            vo.setCaseName(strVal(row, "caseName"));
            vo.setFailCount(longVal(row, "failCount"));
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<DashboardRecentVO> getRecent(Integer limit, String range,
                                              Long envId, Long projectId) {
        List<Execution> list = baseMapper.selectList(
                baseQuery(range, envId, projectId)
                        .orderByDesc("COALESCE(start_time, create_time)")
                        .last("LIMIT " + clampLimit(limit)));

        Set<Long> planIds = new HashSet<>();
        for (Execution e : list) {
            if (e.getPlanId() != null) {
                planIds.add(e.getPlanId());
            }
        }
        Map<Long, String> planNames = loadNames(planIds,
                testPlanMapper::selectBatchIds, TestPlan::getId, TestPlan::getName);

        List<DashboardRecentVO> result = new ArrayList<>(list.size());
        for (Execution e : list) {
            DashboardRecentVO vo = new DashboardRecentVO();
            vo.setExecutionId(e.getId());
            vo.setPlanId(e.getPlanId());
            vo.setPlanName(e.getPlanId() == null ? null : planNames.get(e.getPlanId()));
            vo.setCaseId(e.getCaseId());
            vo.setCaseName(e.getCaseName());
            vo.setEnvId(e.getEnvId());
            vo.setEnvName(e.getEnvName());
            vo.setTriggerType(e.getTriggerType());
            vo.setStatus(e.getStatus());
            vo.setStartTime(e.getStartTime() != null ? e.getStartTime() : e.getCreateTime());
            vo.setDurationMs(e.getDurationMs());
            vo.setTotalRounds(e.getTotalRounds());
            vo.setPassedRounds(e.getPassedRounds());
            vo.setFailedRounds(e.getFailedRounds());
            result.add(vo);
        }
        return result;
    }

    /* ---------------- 聚合实现 ---------------- */

    /** 区间内已完成执行的 KPI 聚合（selectMaps 恒返回 1 行） */
    private DashboardExecutionAggVO selectExecutionAgg(QueryWrapper<Execution> qw) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(qw.select(
                "COUNT(*) AS execCount",
                "COALESCE(SUM(CASE WHEN status = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS successCount",
                "COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failCount",
                "COALESCE(ROUND(AVG(duration_ms)), 0) AS avgDurationMs"));

        Map<String, Object> row = firstRow(rows);
        DashboardExecutionAggVO agg = new DashboardExecutionAggVO();
        agg.setExecCount(longVal(row, "execCount"));
        agg.setSuccessCount(longVal(row, "successCount"));
        agg.setFailCount(longVal(row, "failCount"));
        agg.setAvgDurationMs(longVal(row, "avgDurationMs"));
        return agg;
    }

    /** 按环境名快照分布，无需关联其他表 */
    private List<DashboardDistributionVO> distributionByEnv(String range, Long envId, Long projectId) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(
                finishedQuery(range, envId, projectId)
                        .select("COALESCE(NULLIF(env_name, ''), '未指定环境') AS name",
                                "COUNT(*) AS value")
                        .groupBy("name")
                        .orderByDesc("value"));

        List<DashboardDistributionVO> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            result.add(distribution(strVal(row, "name"), longVal(row, "value")));
        }
        return result;
    }

    /** 按测试计划分布：先按 plan_id 聚合，再批量补计划名并按名合并 */
    private List<DashboardDistributionVO> distributionByPlan(String range, Long envId, Long projectId) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(
                finishedQuery(range, envId, projectId)
                        .select("plan_id AS planId", "COUNT(*) AS value")
                        .groupBy("plan_id"));

        Set<Long> planIds = collectIds(rows, "planId");
        Map<Long, String> names = loadNames(planIds,
                testPlanMapper::selectBatchIds, TestPlan::getId, TestPlan::getName);

        Map<String, Long> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Long id = longOrNull(row, "planId");
            String name = (id == null) ? NO_PLAN : names.getOrDefault(id, NO_PLAN);
            merged.merge(name, longVal(row, "value"), Long::sum);
        }
        return sortDistribution(merged);
    }

    /** 按用例所属模块分布：case_id → tb_test_case.module_id → tb_application_module.name */
    private List<DashboardDistributionVO> distributionByModule(String range, Long envId, Long projectId) {
        List<Map<String, Object>> rows = baseMapper.selectMaps(
                finishedQuery(range, envId, projectId)
                        .select("case_id AS caseId", "COUNT(*) AS value")
                        .groupBy("case_id"));

        Set<Long> caseIds = collectIds(rows, "caseId");
        Map<Long, Long> moduleIdByCase = new HashMap<>();
        if (!caseIds.isEmpty()) {
            for (TestCase c : testCaseMapper.selectBatchIds(caseIds)) {
                if (c.getModuleId() != null) {
                    moduleIdByCase.put(c.getId(), c.getModuleId());
                }
            }
        }
        Set<Long> moduleIds = new HashSet<>(moduleIdByCase.values());
        Map<Long, String> names = loadNames(moduleIds,
                applicationModuleMapper::selectBatchIds,
                ApplicationModule::getId, ApplicationModule::getName);

        Map<String, Long> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Long caseId = longOrNull(row, "caseId");
            Long moduleId = (caseId == null) ? null : moduleIdByCase.get(caseId);
            String name = (moduleId == null) ? NO_MODULE : names.getOrDefault(moduleId, NO_MODULE);
            merged.merge(name, longVal(row, "value"), Long::sum);
        }
        return sortDistribution(merged);
    }

    /* ---------------- 条件构造 ---------------- */

    /**
     * 所有看板查询的公共条件：时间下界 + 项目 + 环境。
     * {@code deleted = 0} 由 {@code @TableLogic} 自动附加，这里不重复写。
     * completedOnly 由调用方追加 status 条件。
     */
    private static QueryWrapper<Execution> baseQuery(String range, Long envId, Long projectId) {
        QueryWrapper<Execution> qw = new QueryWrapper<Execution>()
                .apply("COALESCE(start_time, create_time) >= {0}", sinceOf(range));
        if (projectId != null) {
            qw.eq("project_id", projectId);
        }
        if (envId != null) {
            qw.eq("env_id", envId);
        }
        return qw;
    }

    /** 只统计已完成执行（排除 RUNNING 等中间态） */
    private static QueryWrapper<Execution> finishedQuery(String range, Long envId, Long projectId) {
        return baseQuery(range, envId, projectId).in("status", "SUCCESS", "FAILED");
    }

    /**
     * 解析 7d / 30d / 90d（也接受纯数字），钳制到 1..90 天。
     * 从「今天往前 days-1 天的 00:00」开始，保证包含今天且日期边界自然对齐。
     */
    private static LocalDateTime sinceOf(String range) {
        int days = DEFAULT_RANGE_DAYS;
        if (range != null && !range.isBlank()) {
            String r = range.trim().toLowerCase(Locale.ROOT);
            String num = r.endsWith("d") ? r.substring(0, r.length() - 1) : r;
            try {
                days = Integer.parseInt(num);
            } catch (NumberFormatException ignored) {
                days = DEFAULT_RANGE_DAYS;
            }
        }
        days = Math.max(1, Math.min(MAX_RANGE_DAYS, days));
        return LocalDate.now().minusDays(days - 1L).atStartOfDay();
    }

    private static int clampLimit(Integer limit) {
        if (limit == null || limit < 1) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    /* ---------------- selectMaps 结果处理 ---------------- */

    /** 批量查名称：selectBatchIds 自动附加逻辑删除条件，等价于原来的 LEFT JOIN ... deleted=0 */
    private static <T> Map<Long, String> loadNames(Collection<Long> ids,
                                                   Function<Collection<Long>, List<T>> loader,
                                                   Function<T, Long> idGetter,
                                                   Function<T, String> nameGetter) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<T> list = loader.apply(ids);
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>(list.size());
        for (T item : list) {
            names.put(idGetter.apply(item), nameGetter.apply(item));
        }
        return names;
    }

    private static Set<Long> collectIds(List<Map<String, Object>> rows, String key) {
        Set<Long> ids = new HashSet<>();
        for (Map<String, Object> row : rows) {
            Long id = longOrNull(row, key);
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** 按 value 降序，同值按 name 升序，保证多次请求结果顺序稳定 */
    private static List<DashboardDistributionVO> sortDistribution(Map<String, Long> merged) {
        return merged.entrySet().stream()
                .sorted((a, b) -> {
                    int cmp = Long.compare(b.getValue(), a.getValue());
                    return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
                })
                .map(e -> distribution(e.getKey(), e.getValue()))
                .toList();
    }

    private static DashboardDistributionVO distribution(String name, long value) {
        DashboardDistributionVO vo = new DashboardDistributionVO();
        vo.setName(name);
        vo.setValue(value);
        return vo;
    }

    private static Map<String, Object> firstRow(List<Map<String, Object>> rows) {
        return (rows == null || rows.isEmpty()) ? Map.of() : rows.get(0);
    }

    /** MySQL 驱动对 Map key 的大小写处理可能不同，做一次忽略大小写的兜底查找 */
    private static Object val(Map<String, Object> row, String key) {
        if (row == null || row.isEmpty()) {
            return null;
        }
        Object v = row.get(key);
        if (v != null) {
            return v;
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static long longVal(Map<String, Object> row, String key) {
        Object v = val(row, key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static Long longOrNull(Map<String, Object> row, String key) {
        Object v = val(row, key);
        return v instanceof Number n ? n.longValue() : null;
    }

    private static double doubleVal(Map<String, Object> row, String key) {
        Object v = val(row, key);
        return v instanceof Number n ? n.doubleValue() : 0.0;
    }

    private static String strVal(Map<String, Object> row, String key) {
        Object v = val(row, key);
        return v == null ? "" : v.toString();
    }

    /** 百分比，保留 1 位小数；分母为 0 时返回 0，避免 NaN */
    private static double percent(long numerator, long denominator) {
        return denominator == 0 ? 0.0 : Math.round(numerator * 1000.0 / denominator) / 10.0;
    }
}
