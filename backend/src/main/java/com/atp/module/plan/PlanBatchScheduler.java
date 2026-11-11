package com.atp.module.plan;

import com.atp.module.plan.entity.PlanBatch;
import com.atp.module.plan.mapper.PlanBatchMapper;
import com.atp.module.plan.service.PlanBatchService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 批次定时调度：周期性扫描「已启用且有 cron」的批次，到点触发执行。
 *
 * <p>复用 {@link PlanBatchService#executeBatch(Long, String)}，与手动点「立即执行」共用同一内核。
 * 批次执行已异步化（触发后立即返回 RUNNING 实例），因此防重入改为「查库判断是否仍有运行中的实例」，
 * 否则原来的内存锁会在触发瞬间就释放，导致下一分钟同一批次被重复触发。查库方式在多实例部署下同样有效。
 */
@Component
@RequiredArgsConstructor
public class PlanBatchScheduler {

    private final PlanBatchMapper planBatchMapper;
    private final PlanBatchService planBatchService;

    @Scheduled(fixedRate = 60_000)
    public void scan() {
        List<PlanBatch> batches = planBatchMapper.selectList(
                new QueryWrapper<PlanBatch>().eq("enabled", 1).isNotNull("cron").ne("cron", ""));
        LocalDateTime now = LocalDateTime.now();
        for (PlanBatch batch : batches) {
            if (!shouldRun(batch.getCron(), now)) {
                continue;
            }
            if (planBatchService.hasRunningRun(batch.getId())) {
                continue; // 上一次触发的实例还在后台跑，跳过本次
            }
            try {
                planBatchService.executeBatch(batch.getId(), "SCHEDULED", null);
            } catch (Exception ignored) {
                // 单个批次失败不影响其他批次
            }
        }
    }

    /** 判断给定 cron 在最近 1 分钟内是否应触发一次 */
    private boolean shouldRun(String cron, LocalDateTime now) {
        try {
            CronExpression expr = CronExpression.parse(cron);
            LocalDateTime after = now.minusSeconds(61);
            LocalDateTime next = expr.next(after);
            return next != null && next.isAfter(after) && !next.isAfter(now);
        } catch (Exception e) {
            return false;
        }
    }
}
