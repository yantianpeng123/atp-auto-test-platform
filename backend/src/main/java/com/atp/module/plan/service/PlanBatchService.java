package com.atp.module.plan.service;

import com.atp.common.result.PageResult;
import com.atp.module.plan.dto.PlanBatchForm;
import com.atp.module.plan.vo.PlanBatchDetailVO;
import com.atp.module.plan.vo.PlanBatchRunVO;
import com.atp.module.plan.vo.PlanBatchVO;

import java.util.List;

/**
 * 定时任务批次服务
 */
public interface PlanBatchService {

    /** 批次分页列表（按项目隔离；可选名称/启用过滤） */
    PageResult<PlanBatchVO> list(Long projectId, String name, Boolean enabled, long page, long size);

    /** 新建批次（同步写入关联计划） */
    void create(PlanBatchForm form);

    /** 编辑批次（重建关联计划） */
    void update(PlanBatchForm form);

    /** 删除批次（逻辑删除批次，物理删除关联） */
    void delete(Long id);

    /** 启/停用定时 */
    void toggleEnabled(Long id, Boolean enabled);

    /**
     * 触发批次执行：创建运行实例（RUNNING）后立即返回，真正的执行提交到后台线程池推进，
     * 调用方凭返回的 runId 轮询 {@link #getRun(Long)}。手动 / 定时 / CI 三种入口共用本方法，
     * 不再有「跑完才返回」的同步通道，避免长批次 HTTP 超时或占住调度线程。
     *
     * @param id          批次ID
     * @param triggerType 触发方式 MANUAL / SCHEDULED / CI
     * @param envId       执行环境ID（可空，非空时覆盖计划默认环境）
     */
    PlanBatchRunVO executeBatch(Long id, String triggerType, Long envId);

    /**
     * 异步触发批次执行（供 CI 调用）：与手动触发共用同一套内核，仅返回 runId。
     *
     * @return 运行实例ID（用于轮询）
     */
    Long executeBatchAsync(Long id, String triggerType, Long envId);

    /** 该批次是否仍有运行中的实例（供定时调度防重入） */
    boolean hasRunningRun(Long batchId);

    /** 轮询：获取某次运行的实时状态（按明细实时聚合计数） */
    PlanBatchRunVO getRun(Long runId);

    /** 某批次的运行历史（按时间倒序） */
    List<PlanBatchRunVO> getRuns(Long batchId);

    /** 批次详情（含关联计划列表） */
    PlanBatchDetailVO getDetail(Long id);
}
