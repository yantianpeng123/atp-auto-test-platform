package com.atp.module.plan.service.impl;

import com.atp.common.exception.BizException;
import com.atp.common.result.PageResult;
import com.atp.common.result.ResultCode;
import com.atp.module.plan.dto.PlanBatchForm;
import com.atp.module.plan.dto.PlanExecuteResult;
import com.atp.module.plan.entity.PlanBatch;
import com.atp.module.plan.entity.PlanBatchItem;
import com.atp.module.plan.entity.PlanBatchRun;
import com.atp.module.plan.entity.PlanBatchRunItem;
import com.atp.module.plan.entity.TestPlan;
import com.atp.module.plan.mapper.PlanBatchItemMapper;
import com.atp.module.plan.mapper.PlanBatchMapper;
import com.atp.module.plan.mapper.PlanBatchRunItemMapper;
import com.atp.module.plan.mapper.PlanBatchRunMapper;
import com.atp.module.plan.mapper.TestPlanMapper;
import com.atp.module.plan.service.PlanBatchService;
import com.atp.module.plan.service.TestPlanService;
import com.atp.module.plan.vo.PlanBatchDetailVO;
import com.atp.module.plan.vo.PlanBatchRunItemVO;
import com.atp.module.plan.vo.PlanBatchRunVO;
import com.atp.module.plan.vo.PlanBatchVO;
import com.atp.module.notify.event.NotifyEvent;
import com.atp.module.notify.event.NotifyPayload;
import com.atp.module.user.entity.User;
import com.atp.module.user.mapper.UserMapper;
import com.atp.security.UserPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 定时任务批次服务实现：批次 CRUD + 批量执行（串行/并行）+ 运行看板。
 *
 * <p>「单个计划执行」复用既有的 {@link TestPlanService#executePlan(Long)}，
 * 与测试计划的手动/定时执行共用同一套内核，耦合最小。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class PlanBatchServiceImpl implements PlanBatchService {

    private final PlanBatchMapper planBatchMapper;
    private final PlanBatchItemMapper planBatchItemMapper;
    private final PlanBatchRunMapper planBatchRunMapper;
    private final PlanBatchRunItemMapper planBatchRunItemMapper;
    private final TestPlanMapper testPlanMapper;
    private final TestPlanService testPlanService;
    private final UserMapper userMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** 批次执行线程池：手动 / 定时 / CI 触发均提交到此处，HTTP 立即返回 RUNNING 实例 */
    private final ExecutorService batchExecutor = Executors.newFixedThreadPool(8);

    @Override
    public PageResult<PlanBatchVO> list(Long projectId, String name, Boolean enabled, long page, long size) {
        Page<PlanBatch> p = new Page<>(page, size);
        QueryWrapper<PlanBatch> qw = new QueryWrapper<>();
        if (projectId != null) {
            qw.eq("project_id", projectId);
        }
        if (name != null && !name.isBlank()) {
            qw.like("name", name);
        }
        if (enabled != null) {
            qw.eq("enabled", enabled ? 1 : 0);
        }
        qw.orderByDesc("update_time");
        Page<PlanBatch> result = planBatchMapper.selectPage(p, qw);

        List<PlanBatchVO> vos = new ArrayList<>();
        for (PlanBatch b : result.getRecords()) {
            vos.add(toVO(b));
        }
        return PageResult.<PlanBatchVO>builder()
                .records(vos)
                .total(result.getTotal())
                .page(result.getCurrent())
                .size(result.getSize())
                .build();
    }

    private PlanBatchVO toVO(PlanBatch b) {
        PlanBatchVO vo = new PlanBatchVO();
        vo.setId(b.getId());
        vo.setProjectId(b.getProjectId());
        vo.setName(b.getName());
        vo.setStrategy(b.getStrategy());
        vo.setFailContinue(b.getFailContinue() != null && b.getFailContinue() == 1);
        vo.setMaxConcurrency(b.getMaxConcurrency());
        vo.setCron(b.getCron());
        vo.setEnabled(b.getEnabled() != null && b.getEnabled() == 1);
        vo.setLastRunId(b.getLastRunId());
        vo.setCreateTime(b.getCreateTime());
        vo.setUpdateTime(b.getUpdateTime());
        if (b.getLastRunId() != null) {
            PlanBatchRun run = planBatchRunMapper.selectById(b.getLastRunId());
            if (run != null) {
                vo.setLastRunTime(run.getEndTime());
                vo.setLastRunStatus(run.getStatus());
            }
        }
        return vo;
    }

    @Override
    public void create(PlanBatchForm form) {

        //新增根据项目id和名称 无法新增
       long exist= planBatchMapper.selectCount(new QueryWrapper<PlanBatch>()
                .eq("project_id",form.getProjectId())
                .eq("name",form.getName()));
       if(exist>0){
           throw new BizException(ResultCode.PLAN_NAME_EXISTS);
       }

        PlanBatch b = new PlanBatch();
        b.setProjectId(form.getProjectId());
        b.setName(form.getName());
        b.setStrategy(normalizeStrategy(form.getStrategy()));
        b.setFailContinue(Boolean.TRUE.equals(form.getFailContinue()) ? 1 : 0);
        b.setMaxConcurrency(normalizeConcurrency(form.getMaxConcurrency()));
        b.setCron(normalizeCron(form.getCron()));
        b.setEnabled(Boolean.TRUE.equals(form.getEnabled()) ? 1 : 0);
        planBatchMapper.insert(b);
        saveItems(b.getId(), form.getPlanIds());
    }

    @Override
    public void update(PlanBatchForm form) {
        if (form.getId() == null) {
            throw new BizException(ResultCode.BAD_REQUEST, "批次ID不能为空");
        }
        PlanBatch b = planBatchMapper.selectById(form.getId());
        if (b == null) {
            throw new BizException(ResultCode.BATCH_NOT_FOUND);
        }
        long exist= planBatchMapper.selectCount(new QueryWrapper<PlanBatch>()
                .eq("project_id",form.getProjectId())
                .eq("name",form.getName())
                .ne("id",form.getId()));
        if(exist>0){
            throw new BizException(ResultCode.BATCH_NAME_EXISTS);
        }



        b.setProjectId(form.getProjectId());
        b.setName(form.getName());
        b.setStrategy(normalizeStrategy(form.getStrategy()));
        b.setFailContinue(Boolean.TRUE.equals(form.getFailContinue()) ? 1 : 0);
        b.setMaxConcurrency(normalizeConcurrency(form.getMaxConcurrency()));
        b.setCron(normalizeCron(form.getCron()));
        b.setEnabled(Boolean.TRUE.equals(form.getEnabled()) ? 1 : 0);
        planBatchMapper.updateById(b);
        saveItems(b.getId(), form.getPlanIds());
    }

    /**
     * 重建关联计划：物理删除旧关联后重新插入（tb_plan_batch_item 无 deleted 列，即为物理删除）。
     */
    private void saveItems(Long batchId, List<Long> planIds) {
        planBatchItemMapper.delete(new QueryWrapper<PlanBatchItem>().eq("batch_id", batchId));
        if (planIds == null || planIds.isEmpty()) {
            return;
        }
        int order = 1;
        for (Long planId : planIds) {
            PlanBatchItem item = new PlanBatchItem();
            item.setBatchId(batchId);
            item.setPlanId(planId);
            item.setSortOrder(order++);
            planBatchItemMapper.insert(item);
        }
    }

    @Override
    public void delete(Long id) {
        PlanBatch b = planBatchMapper.selectById(id);
        if (b == null) {
            throw new BizException(ResultCode.BATCH_NOT_FOUND);
        }
        planBatchMapper.deleteById(id); // @TableLogic 逻辑删除
        planBatchItemMapper.delete(new QueryWrapper<PlanBatchItem>().eq("batch_id", id)); // 物理删除关联
    }

    @Override
    public void toggleEnabled(Long id, Boolean enabled) {
        PlanBatch b = planBatchMapper.selectById(id);
        if (b == null) {
            throw new BizException(ResultCode.BATCH_NOT_FOUND);
        }
        b.setEnabled(Boolean.TRUE.equals(enabled) ? 1 : 0);
        planBatchMapper.updateById(b);
    }

    @Override
    public PlanBatchRunVO executeBatch(Long id, String triggerType, Long envId) {
        PlanBatch batch = planBatchMapper.selectById(id);
        if (batch == null) {
            throw new BizException(ResultCode.BATCH_NOT_FOUND);
        }
        PlanBatchRun run = createRun(batch, triggerType, envId);
        submitExecution(batch, run, envId);
        // 立即返回 RUNNING 实例：前端 / 调度器 / CI 凭 runId 轮询 getRun
        return toRunVO(run);
    }

    /** 异步触发批次执行（供 CI 调用）：与手动触发共用同一内核，仅返回 runId */
    @Override
    public Long executeBatchAsync(Long id, String triggerType, Long envId) {
        return executeBatch(id, triggerType, envId).getId();
    }

    /**
     * 该批次是否仍有运行中的实例。
     * 只统计近 2 小时内的 RUNNING，避免进程崩溃留下的僵尸记录永久阻塞调度。
     */
    @Override
    public boolean hasRunningRun(Long batchId) {
        return planBatchRunMapper.selectCount(new QueryWrapper<PlanBatchRun>()
                .eq("batch_id", batchId)
                .eq("status", "RUNNING")
                .ge("start_time", LocalDateTime.now().minusHours(2))) > 0;
    }

    /**
     * 把真正的执行提交到后台线程池。
     * 异步线程继承调用方的登录上下文，保证「执行人」与完成通知里的归属不因换线程丢失。
     */
    private void submitExecution(PlanBatch batch, PlanBatchRun run, Long envId) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
        batchExecutor.submit(() -> {
            try {
                SecurityContextHolder.setContext(context);
                executeCore(batch, run, envId);
            } catch (Exception e) {
                log.error("异步批次执行异常 batchId={} runId={}", batch.getId(), run.getId(), e);
                markRunFailed(run);
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
    }

    /** 后台执行整体异常时把运行实例收敛为 FAILED，避免永远停在 RUNNING */
    private void markRunFailed(PlanBatchRun run) {
        try {
            run.setStatus("FAILED");
            run.setEndTime(LocalDateTime.now());
            if (run.getDurationMs() == null && run.getStartTime() != null) {
                run.setDurationMs(Duration.between(run.getStartTime(), run.getEndTime()).toMillis());
            }
            planBatchRunMapper.updateById(run);
        } catch (Exception e) {
            log.warn("批次运行状态回写失败 runId={}", run.getId(), e);
        }
    }

    /** 创建运行实例头与明细（QUEUED），返回运行实例 */
    private PlanBatchRun createRun(PlanBatch batch, String triggerType, Long envId) {
        List<PlanBatchItem> items = planBatchItemMapper.selectList(
                new QueryWrapper<PlanBatchItem>().eq("batch_id", batch.getId()).orderByAsc("sort_order"));

        PlanBatchRun run = new PlanBatchRun();
        run.setBatchId(batch.getId());
        run.setTriggerType(triggerType == null ? "MANUAL" : triggerType);
        run.setEnvId(envId);
        run.setStatus("RUNNING");
        int total = items.size();
        run.setTotal(total);
        run.setPassed(0);
        run.setFailed(0);
        run.setRunning(0);
        run.setQueued(total);
        run.setStartTime(LocalDateTime.now());
        planBatchRunMapper.insert(run);

        for (PlanBatchItem item : items) {
            PlanBatchRunItem ri = new PlanBatchRunItem();
            ri.setRunId(run.getId());
            ri.setPlanId(item.getPlanId());
            TestPlan tp = testPlanMapper.selectById(item.getPlanId());
            ri.setPlanName(tp == null ? null : tp.getName());
            ri.setSortOrder(item.getSortOrder());
            ri.setStatus("QUEUED");
            planBatchRunItemMapper.insert(ri);
        }
        return run;
    }

    /** 执行核心：串行/并行跑计划、聚合最终状态、发布 BATCH_DONE 通知事件 */
    private void executeCore(PlanBatch batch, PlanBatchRun run, Long envId) {
        List<PlanBatchRunItem> runItems = planBatchRunItemMapper.selectList(
                new QueryWrapper<PlanBatchRunItem>().eq("run_id", run.getId()).orderByAsc("sort_order"));

        boolean parallel = "PARALLEL".equals(batch.getStrategy());
        boolean failContinue = batch.getFailContinue() != null && batch.getFailContinue() == 1;

        if (!parallel) {
            // 串行：前一个失败且不允许继续则后续跳过
            boolean stop = false;
            for (PlanBatchRunItem ri : runItems) {
                if (stop) {
                    markSkipped(ri);
                    continue;
                }
                boolean ok = runOne(ri, envId);
                if (!ok && !failContinue) {
                    stop = true;
                }
            }
        } else {
            // 并行：按最大并发数提交任务
            int concurrency = normalizeConcurrency(batch.getMaxConcurrency());
            ExecutorService pool = Executors.newFixedThreadPool(concurrency);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (PlanBatchRunItem ri : runItems) {
                    futures.add(pool.submit(() -> runOne(ri, envId)));
                }
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (Exception ignored) {
                        // 单个计划异常已在 runOne 内记录，这里忽略
                    }
                }
            } finally {
                pool.shutdown();
            }
        }

        // 汇总并落库最终状态
        recountRun(run);
        batch.setLastRunId(run.getId());
        planBatchMapper.updateById(batch);

        // 批次整体执行完成后发布 BATCH_DONE 通知事件（供「批次执行完成」规则触发）
        publishBatchDone(batch, run);
    }

    /** 批次执行完成后发布 BATCH_DONE 事件，供通知中心「批次执行完成」规则使用 */
    private void publishBatchDone(PlanBatch batch, PlanBatchRun run) {
        try {
            Long executorId = currentUserId();
            String executorName = null;
            if (executorId != null) {
                User u = userMapper.selectById(executorId);
                if (u != null) {
                    executorName = u.getUsername();
                }
            }
            NotifyPayload p = new NotifyPayload();
            p.setProjectId(batch.getProjectId());
            p.setEvent("BATCH_DONE");
            p.setExecutionId(run.getId());
            p.setCaseName(batch.getName());
            p.setStatus(run.getFailed() == null || run.getFailed() == 0 ? "SUCCESS" : "FAILED");
            p.setTotalRounds(run.getTotal());
            p.setPassedRounds(run.getPassed());
            p.setFailedRounds(run.getFailed());
            p.setExecutorId(executorId);
            p.setExecutorName(executorName);
            p.setLinkUrl("/plan/batch/" + batch.getId());
            eventPublisher.publishEvent(new NotifyEvent(this, p));
        } catch (Exception e) {
            log.warn("批次完成通知事件发布失败 batchId={}", batch.getId(), e);
        }
    }

    /** 取当前登录用户 ID（无登录上下文时返回 null） */
    private Long currentUserId() {
        try {
            Object principal = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
            if (principal instanceof UserPrincipal up) {
                return up.getId();
            }
        } catch (Exception ignored) {
            // 非 Web 上下文或尚未认证
        }
        return null;
    }

    /** 执行单个计划，更新其运行明细，返回是否成功 */
    private boolean runOne(PlanBatchRunItem ri, Long envId) {
        ri.setStatus("RUNNING");
        ri.setStartTime(LocalDateTime.now());
        planBatchRunItemMapper.updateById(ri);
        boolean success;
        try {
            PlanExecuteResult res = testPlanService.executePlan(ri.getPlanId(), envId);
            ri.setStatus("SUCCESS");
            ri.setDurationMs(res.getDurationMs());
            // 取该计划最新一条执行记录作为报告入口（复用 tb_execution）
            TestPlan tp = testPlanMapper.selectById(ri.getPlanId());
            if (tp != null) {
                ri.setExecutionId(tp.getLastRunId());
            }
            success = true;
        } catch (Exception e) {
            ri.setStatus("FAILED");
            ri.setErrorMsg(truncate(e.getMessage()));
            success = false;
        }
        ri.setEndTime(LocalDateTime.now());
        planBatchRunItemMapper.updateById(ri);
        return success;
    }

    /** 标记未执行的计划为跳过 */
    private void markSkipped(PlanBatchRunItem ri) {
        ri.setStatus("SKIPPED");
        ri.setEndTime(LocalDateTime.now());
        planBatchRunItemMapper.updateById(ri);
    }

    /** 按明细实时聚合计数，并落库最终状态（仅在本次执行结束时调用） */
    private void recountRun(PlanBatchRun run) {
        List<PlanBatchRunItem> items = planBatchRunItemMapper.selectList(
                new QueryWrapper<PlanBatchRunItem>().eq("run_id", run.getId()));
        int passed = 0;
        int failed = 0;
        int running = 0;
        int queued = 0;
        for (PlanBatchRunItem ri : items) {
            switch (ri.getStatus()) {
                case "SUCCESS" -> passed++;
                case "RUNNING" -> running++;
                case "QUEUED" -> queued++;
                default -> failed++; // FAILED + SKIPPED
            }
        }
        run.setPassed(passed);
        run.setFailed(failed);
        run.setRunning(running);
        run.setQueued(queued);
        run.setEndTime(LocalDateTime.now());
        run.setDurationMs(Duration.between(run.getStartTime(), run.getEndTime()).toMillis());
        String status;
        if (failed == 0) {
            status = "SUCCESS";
        } else if (passed == 0) {
            status = "FAILED";
        } else {
            status = "PARTIAL_FAILED";
        }
        run.setStatus(status);
        planBatchRunMapper.updateById(run);
    }

    @Override
    public PlanBatchRunVO getRun(Long runId) {
        PlanBatchRun run = planBatchRunMapper.selectById(runId);
        if (run == null) {
            throw new BizException(ResultCode.NOT_FOUND, "运行实例不存在");
        }
        return toRunVO(run);
    }

    @Override
    public List<PlanBatchRunVO> getRuns(Long batchId) {
        List<PlanBatchRun> runs = planBatchRunMapper.selectList(
                new QueryWrapper<PlanBatchRun>().eq("batch_id", batchId).orderByDesc("id"));
        List<PlanBatchRunVO> vos = new ArrayList<>();
        for (PlanBatchRun run : runs) {
            vos.add(toRunVO(run));
        }
        return vos;
    }

    @Override
    public PlanBatchDetailVO getDetail(Long id) {
        PlanBatch b = planBatchMapper.selectById(id);
        if (b == null) {
            throw new BizException(ResultCode.BATCH_NOT_FOUND);
        }
        PlanBatchDetailVO vo = new PlanBatchDetailVO();
        BeanUtils.copyProperties(toVO(b), vo);

        List<PlanBatchItem> items = planBatchItemMapper.selectList(
                new QueryWrapper<PlanBatchItem>().eq("batch_id", id).orderByAsc("sort_order"));
        List<PlanBatchDetailVO.PlanBrief> plans = new ArrayList<>();
        for (PlanBatchItem it : items) {
            TestPlan tp = testPlanMapper.selectById(it.getPlanId());
            PlanBatchDetailVO.PlanBrief pb = new PlanBatchDetailVO.PlanBrief();
            pb.setId(it.getPlanId());
            pb.setName(tp == null ? null : tp.getName());
            pb.setSortOrder(it.getSortOrder());
            plans.add(pb);
        }
        vo.setPlans(plans);
        return vo;
    }

    /** 运行实例 → 出参，并实时聚合明细计数（不修改运行实例本身） */
    private PlanBatchRunVO toRunVO(PlanBatchRun run) {
        PlanBatchRunVO vo = new PlanBatchRunVO();
        vo.setId(run.getId());
        vo.setBatchId(run.getBatchId());
        PlanBatch batch = planBatchMapper.selectById(run.getBatchId());
        vo.setBatchName(batch != null ? batch.getName() : null);
        vo.setTriggerType(run.getTriggerType());
        vo.setStartTime(run.getStartTime());
        vo.setEndTime(run.getEndTime());
        vo.setDurationMs(run.getDurationMs());
        vo.setStatus(run.getStatus());

        List<PlanBatchRunItem> items = planBatchRunItemMapper.selectList(
                new QueryWrapper<PlanBatchRunItem>().eq("run_id", run.getId()).orderByAsc("sort_order"));
        List<PlanBatchRunItemVO> ivos = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int running = 0;
        int queued = 0;
        for (PlanBatchRunItem ri : items) {
            PlanBatchRunItemVO ivo = new PlanBatchRunItemVO();
            ivo.setId(ri.getId());
            ivo.setRunId(ri.getRunId());
            ivo.setPlanId(ri.getPlanId());
            ivo.setPlanName(ri.getPlanName());
            ivo.setSortOrder(ri.getSortOrder());
            ivo.setStatus(ri.getStatus());
            ivo.setExecutionId(ri.getExecutionId());
            ivo.setDurationMs(ri.getDurationMs());
            ivo.setErrorMsg(ri.getErrorMsg());
            ivo.setStartTime(ri.getStartTime());
            ivo.setEndTime(ri.getEndTime());
            ivos.add(ivo);
            switch (ri.getStatus()) {
                case "SUCCESS" -> passed++;
                case "RUNNING" -> running++;
                case "QUEUED" -> queued++;
                default -> failed++;
            }
        }
        vo.setItems(ivos);
        vo.setTotal(items.size());
        vo.setPassed(passed);
        vo.setFailed(failed);
        vo.setRunning(running);
        vo.setQueued(queued);
        return vo;
    }

    private String normalizeStrategy(String s) {
        return "PARALLEL".equals(s) ? "PARALLEL" : "SERIAL";
    }

    private int normalizeConcurrency(Integer c) {
        return (c == null || c < 1) ? 3 : c;
    }

    private String normalizeCron(String cron) {
        return (cron == null || cron.isBlank()) ? null : cron.trim();
    }

    private String truncate(String msg) {
        if (msg == null) {
            return null;
        }
        return msg.length() > 2000 ? msg.substring(0, 2000) : msg;
    }
}
