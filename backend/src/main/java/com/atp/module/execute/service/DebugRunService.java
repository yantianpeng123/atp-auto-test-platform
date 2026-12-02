package com.atp.module.execute.service;

import com.atp.common.result.PageResult;
import com.atp.module.env.entity.TestEnv;
import com.atp.module.execute.dto.CaseDraftExecuteRequest;
import com.atp.module.execute.vo.CaseExecuteVO;
import com.atp.module.execute.vo.DebugRunDetailVO;
import com.atp.module.execute.vo.DebugRunSummaryVO;
import com.atp.module.testcase.vo.CaseStepVO;

import java.util.List;

/**
 * 调试运行记录服务（tb_debug_run）。
 *
 * <p>职责单一：给「草稿试运行」留痕。不参与报告中心、看板、计划批次、CI 与通知，
 * 也不向 tb_execution 写任何数据。
 */
public interface DebugRunService {

    /**
     * 保存一次调试记录。任何异常都只记日志、不抛出 —— 留痕失败不能影响调试本身。
     *
     * @param projectId 当前项目ID（为空时不落库，避免产生无法归属的行）
     * @param req       草稿执行入参（取 caseId / caseName）
     * @param env       执行环境（取名称快照）
     * @param result    执行结果
     * @param steps     当时实际执行的步骤定义
     */
    void save(Long projectId, CaseDraftExecuteRequest req, TestEnv env,
              CaseExecuteVO result, List<CaseStepVO> steps);

    /** 调试记录分页（项目隔离，可按用例过滤）；列表不返回 JSON 快照 */
    PageResult<DebugRunSummaryVO> page(Long projectId, Long caseId, long page, long size);

    /** 调试记录详情；不存在返回 null，JSON 解析失败时 result 为 null 但摘要仍返回 */
    DebugRunDetailVO detail(Long id);

    /** 清理超期与超量记录（只作用于 tb_debug_run），返回删除行数 */
    int cleanup();
}
