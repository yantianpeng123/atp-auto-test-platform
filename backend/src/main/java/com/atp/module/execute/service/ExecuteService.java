package com.atp.module.execute.service;

import com.atp.module.execute.dto.CaseDraftExecuteRequest;
import com.atp.module.execute.dto.CaseExecuteRequest;
import com.atp.module.execute.dto.ExecutionRetryRequest;
import com.atp.module.execute.vo.CaseExecuteVO;
import com.atp.module.execute.vo.ExecutionReportVO;
import com.atp.module.execute.vo.ExecutionSummaryVO;
import com.atp.common.result.PageResult;

/**
 * 用例执行服务。
 */
public interface ExecuteService {

    /**
     * 单用例调试执行（同步）。
     *
     * @param caseId  用例 ID
     * @param request 执行入参（环境 ID）
     * @return 执行汇总结果
     */
    CaseExecuteVO executeCase(Long caseId, CaseExecuteRequest request);

    /**
     * 草稿试运行：直接执行前端当前编辑态的步骤，<b>不读取数据库中的用例定义</b>，
     * 未保存的新用例也能调试。
     *
     * <p>结果<strong>不写入 tb_execution</strong>（不产生执行报告、不触发通知、不进 CI 门禁），
     * 只按需落 tb_debug_run 作为调试留痕，与测试报告数据完全隔离。
     *
     * @param request   草稿入参（环境 + 步骤 + 可选 caseId 用于取数据集）
     * @param projectId 当前项目 ID（调试记录归属；为空则不落调试记录）
     * @return 执行汇总结果（executionId 恒为 null）
     */
    CaseExecuteVO executeDraft(CaseDraftExecuteRequest request, Long projectId);

    /**
     * 精确重试：以某次执行报告为模板，仅重跑失败步骤或指定步骤，生成一条新的 RETRY 执行记录。
     * 未重跑的步骤沿用原报告结果并恢复其变量，不会重复发起请求。
     *
     * @param executionId 作为模板的原执行记录 ID
     * @return 新生成的执行记录 ID（新报告入口）
     */
    Long retryExecution(Long executionId, ExecutionRetryRequest request);

    /**
     * 查询用例最近一次执行记录（持久化数据）。
     *
     * @param caseId 用例 ID
     * @return 最近一次执行结果；无记录时返回 null
     */
    CaseExecuteVO getLatestExecution(Long caseId);

    /**
     * 按 executionId 查询单次执行报告（含轮次/步骤/断言明细）。
     *
     * @param id 执行记录 ID
     * @return 完整报告 VO
     */
    ExecutionReportVO getExecutionReport(Long id);

    /**
     * 执行记录分页列表（报告中心）。
     * 支持项目隔离、用例/计划名关键字、状态过滤。
     *
     * @param projectId 项目ID（项目隔离；为 null 时不限制）
     * @param keyword   用例名/计划名关键字（模糊）
     * @param status    状态过滤（SUCCESS/FAILED/RUNNING）
     * @param page      页码（从 1）
     * @param size      每页大小
     */
    PageResult<ExecutionSummaryVO> getReportPage(Long projectId, String keyword, String status, long page, long size);
}
