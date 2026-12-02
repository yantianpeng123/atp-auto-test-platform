package com.atp.module.execute.controller;

import com.atp.common.result.Result;
import com.atp.common.result.PageResult;
import com.atp.module.execute.dto.CaseDraftExecuteRequest;
import com.atp.module.execute.dto.CaseExecuteRequest;
import com.atp.module.execute.dto.ExecutionRetryRequest;
import com.atp.module.execute.service.DebugRunService;
import com.atp.module.execute.service.ExecuteService;
import com.atp.module.execute.vo.CaseExecuteVO;
import com.atp.module.execute.vo.DebugRunDetailVO;
import com.atp.module.execute.vo.DebugRunSummaryVO;
import com.atp.module.execute.vo.ExecutionReportVO;
import com.atp.module.execute.vo.ExecutionSummaryVO;
import com.atp.security.ProjectAccessInterceptor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用例执行接口。
 *
 * <p><b>两套数据完全隔离</b>：
 * <ul>
 *   <li>{@code /case/{id}}、{@code /{executionId}}、{@code /list} —— 正式执行与测试报告，数据在 tb_execution；</li>
 *   <li>{@code /draft}、{@code /debug/**} —— 草稿调试与调试留痕，数据在 tb_debug_run，
 *       不产生报告、不进统计、不触发通知。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/execute")
@RequiredArgsConstructor
public class ExecuteController {

    private final ExecuteService executeService;
    private final DebugRunService debugRunService;

    /** 单用例调试执行 */
    @PostMapping("/case/{caseId}")
    public Result<CaseExecuteVO> executeCase(@PathVariable Long caseId,
                                             @Valid @RequestBody CaseExecuteRequest request) {
        return Result.success(executeService.executeCase(caseId, request));
    }

    /**
     * 草稿试运行：执行前端当前编辑态步骤，无需先保存。
     * 结果只落 tb_debug_run，不写 tb_execution。
     */
    @PostMapping("/draft")
    public Result<CaseExecuteVO> executeDraft(@Valid @RequestBody CaseDraftExecuteRequest request,
                                              @RequestHeader(value = ProjectAccessInterceptor.HEADER_PROJECT_ID,
                                                      required = false) Long projectId) {
        return Result.success(executeService.executeDraft(request, projectId));
    }

    /** 调试记录分页（与执行报告列表 /list 独立，互不影响） */
    @GetMapping("/debug/runs")
    public Result<PageResult<DebugRunSummaryVO>> getDebugRuns(
            @RequestHeader(value = ProjectAccessInterceptor.HEADER_PROJECT_ID,
                    required = false) Long projectId,
            @RequestParam(required = false) Long caseId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(debugRunService.page(projectId, caseId, page, size));
    }

    /** 调试记录详情：返回当时的步骤定义与执行结果快照 */
    @GetMapping("/debug/run/{debugRunId}")
    public Result<DebugRunDetailVO> getDebugRun(@PathVariable Long debugRunId) {
        return Result.success(debugRunService.detail(debugRunId));
    }

    /** 查询用例最近一次执行记录（刷新后不丢） */
    @GetMapping("/history/{caseId}")
    public Result<CaseExecuteVO> getHistory(@PathVariable Long caseId) {
        return Result.success(executeService.getLatestExecution(caseId));
    }

    /** 单次执行报告：按 executionId 查询轮次/步骤/断言明细 */
    @GetMapping("/{executionId}")
    public Result<ExecutionReportVO> getReport(@PathVariable Long executionId) {
        return Result.success(executeService.getExecutionReport(executionId));
    }

    /** 精确重试：仅重跑失败步骤 / 指定步骤，返回新生成的执行记录 ID */
    @PostMapping("/{executionId}/retry")
    public Result<Long> retry(@PathVariable Long executionId,
                              @Valid @RequestBody ExecutionRetryRequest request) {
        return Result.success(executeService.retryExecution(executionId, request));
    }

    /** 执行记录分页列表（报告中心）：项目隔离 + 用例/计划名关键字 + 状态过滤 */
    @GetMapping("/list")
    public Result<PageResult<ExecutionSummaryVO>> getReportList(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(executeService.getReportPage(projectId, keyword, status, page, size));
    }
}
