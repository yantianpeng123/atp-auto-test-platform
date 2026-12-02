package com.atp.module.execute.service.impl;

import com.atp.common.result.PageResult;
import com.atp.module.env.entity.TestEnv;
import com.atp.module.execute.core.BodyTruncator;
import com.atp.module.execute.dto.CaseDraftExecuteRequest;
import com.atp.module.execute.entity.DebugRun;
import com.atp.module.execute.mapper.DebugRunMapper;
import com.atp.module.execute.service.DebugRunService;
import com.atp.module.execute.vo.CaseExecuteVO;
import com.atp.module.execute.vo.DebugRunDetailVO;
import com.atp.module.execute.vo.DebugRunSummaryVO;
import com.atp.module.execute.vo.RoundExecuteVO;
import com.atp.module.execute.vo.StepExecuteVO;
import com.atp.module.testcase.vo.CaseStepVO;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 调试运行记录服务实现。
 *
 * <p>隔离要点（见 docs/debug-run-design.md）：
 * <ol>
 *   <li>只读写 tb_debug_run，绝不触碰 tb_execution / tb_execution_detail / tb_execution_assertion；</li>
 *   <li>落库失败只记 warn，不影响调试返回值；</li>
 *   <li>报文统一截断，单条记录体积可控；</li>
 *   <li>调度清理只按本表条件删除。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DebugRunServiceImpl implements DebugRunService {

    /** 调试记录保留天数 */
    private static final int KEEP_DAYS = 14;
    /** 每个用例保留的调试记录条数 */
    private static final int KEEP_PER_CASE = 10;

    /** 列表只查摘要列，不把 draft_json / result_json 拉回内存 */
    private static final String[] SUMMARY_COLUMNS = {
            "id", "project_id", "case_id", "case_name", "env_id", "env_name", "user_id",
            "status", "total_rounds", "total_steps", "passed_steps", "failed_steps",
            "duration_ms", "draft_hash", "create_time"
    };

    private final DebugRunMapper debugRunMapper;
    private final ObjectMapper objectMapper;

    @Override
    public void save(Long projectId, CaseDraftExecuteRequest req, TestEnv env,
                     CaseExecuteVO result, List<CaseStepVO> steps) {
        if (projectId == null) {
            log.debug("无项目上下文，跳过调试记录落库");
            return;
        }
        try {
            String draftJson = objectMapper.writeValueAsString(steps == null ? List.of() : steps);

            // 先深拷贝再截断，避免把截断后的报文回给前端（前端要看完整响应）
            CaseExecuteVO snapshot = objectMapper.readValue(
                    objectMapper.writeValueAsString(result), CaseExecuteVO.class);
            truncateSnapshot(snapshot);

            DebugRun run = new DebugRun();
            run.setProjectId(projectId);
            run.setCaseId(req.getCaseId());
            run.setCaseName(req.getCaseName());
            run.setEnvId(env == null ? null : env.getId());
            run.setEnvName(env == null ? null : env.getName());
            run.setUserId(currentUserId());
            run.setStatus(result.getStatus());
            run.setTotalRounds(result.getTotalRounds());
            run.setDurationMs(result.getDurationMs());
            run.setDraftHash(sha256(draftJson));
            run.setDraftJson(draftJson);
            run.setResultJson(objectMapper.writeValueAsString(snapshot));

            int total = 0, passed = 0, failed = 0;
            if (snapshot.getRounds() != null) {
                for (RoundExecuteVO r : snapshot.getRounds()) {
                    int size = r.getSteps() == null ? 0 : r.getSteps().size();
                    total += size;
                    passed += r.getPassedSteps() == null ? 0 : r.getPassedSteps();
                    failed += r.getFailedSteps() == null ? 0 : r.getFailedSteps();
                }
            }
            run.setTotalSteps(total);
            run.setPassedSteps(passed);
            run.setFailedSteps(failed);

            debugRunMapper.insert(run);
        } catch (Exception e) {
            // 留痕是「锦上添花」，任何失败都不能让调试报错
            log.warn("调试记录落库失败（不影响调试结果）：caseId={} cause={}",
                    req.getCaseId(), e.getMessage());
        }
    }

    @Override
    public PageResult<DebugRunSummaryVO> page(Long projectId, Long caseId, long page, long size) {
        if (projectId == null) {
            return PageResult.<DebugRunSummaryVO>builder()
                    .records(List.of()).total(0).page(page).size(size).build();
        }
        QueryWrapper<DebugRun> qw = new QueryWrapper<DebugRun>()
                .select(SUMMARY_COLUMNS)
                .eq("project_id", projectId);
        if (caseId != null) {
            qw.eq("case_id", caseId);
        }
        qw.orderByDesc("create_time").orderByDesc("id");

        Page<DebugRun> p = debugRunMapper.selectPage(new Page<>(page, size), qw);
        List<DebugRunSummaryVO> records = new ArrayList<>(p.getRecords().size());
        for (DebugRun r : p.getRecords()) {
            records.add(toSummary(r));
        }
        return PageResult.<DebugRunSummaryVO>builder()
                .records(records).total(p.getTotal()).page(page).size(size).build();
    }

    @Override
    public DebugRunDetailVO detail(Long id) {
        DebugRun run = debugRunMapper.selectById(id);
        if (run == null) {
            return null;
        }
        CaseExecuteVO result = null;
        try {
            if (run.getResultJson() != null) {
                result = objectMapper.readValue(run.getResultJson(), CaseExecuteVO.class);
            }
        } catch (Exception e) {
            log.warn("调试记录结果快照解析失败：id={} cause={}", id, e.getMessage());
        }
        List<CaseStepVO> steps = List.of();
        try {
            if (run.getDraftJson() != null) {
                steps = objectMapper.readValue(run.getDraftJson(), new TypeReference<List<CaseStepVO>>() {
                });
            }
        } catch (Exception e) {
            log.warn("调试记录步骤快照解析失败：id={} cause={}", id, e.getMessage());
        }

        DebugRunSummaryVO s = toSummary(run);
        return DebugRunDetailVO.builder()
                .debugRunId(s.getDebugRunId())
                .caseId(s.getCaseId())
                .caseName(s.getCaseName())
                .envId(s.getEnvId())
                .envName(s.getEnvName())
                .status(s.getStatus())
                .totalRounds(s.getTotalRounds())
                .totalSteps(s.getTotalSteps())
                .passedSteps(s.getPassedSteps())
                .failedSteps(s.getFailedSteps())
                .durationMs(s.getDurationMs())
                .draftHash(s.getDraftHash())
                .createTime(s.getCreateTime())
                .steps(steps)
                .result(result)
                .build();
    }

    @Override
    public int cleanup() {
        try {
            LocalDateTime before = LocalDateTime.now().minusDays(KEEP_DAYS);
            int expired = debugRunMapper.purgeBefore(before);
            int overflow = debugRunMapper.purgeExtraPerCase(KEEP_PER_CASE);
            if (expired + overflow > 0) {
                log.info("调试记录清理完成：超期 {} 条，超量 {} 条（保留 {} 天 / 每用例 {} 条）",
                        expired, overflow, KEEP_DAYS, KEEP_PER_CASE);
            }
            return expired + overflow;
        } catch (Exception e) {
            log.warn("调试记录清理失败：{}", e.getMessage());
            return 0;
        }
    }

    /** 每天 03:20 清理；只操作 tb_debug_run */
    @Scheduled(cron = "0 20 3 * * ?")
    public void scheduledCleanup() {
        cleanup();
    }

    /** 截断快照里的报文（拷贝出来的对象，不影响返回给前端的原始结果） */
    private void truncateSnapshot(CaseExecuteVO snapshot) {
        if (snapshot == null || snapshot.getRounds() == null) {
            return;
        }
        for (RoundExecuteVO round : snapshot.getRounds()) {
            if (round.getSteps() == null) {
                continue;
            }
            for (StepExecuteVO step : round.getSteps()) {
                step.setResponseBody(BodyTruncator.truncate(step.getResponseBody()));
                step.setRequestBody(BodyTruncator.truncate(step.getRequestBody()));
                step.setRequestHeaders(BodyTruncator.truncate(step.getRequestHeaders()));
                step.setResponseHeaders(BodyTruncator.truncate(step.getResponseHeaders()));
            }
        }
    }

    private DebugRunSummaryVO toSummary(DebugRun r) {
        return DebugRunSummaryVO.builder()
                .debugRunId(r.getId())
                .caseId(r.getCaseId())
                .caseName(r.getCaseName())
                .envId(r.getEnvId())
                .envName(r.getEnvName())
                .status(r.getStatus())
                .totalRounds(r.getTotalRounds())
                .totalSteps(r.getTotalSteps())
                .passedSteps(r.getPassedSteps())
                .failedSteps(r.getFailedSteps())
                .durationMs(r.getDurationMs())
                .draftHash(r.getDraftHash())
                .createTime(r.getCreateTime())
                .build();
    }

    private static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    private Long currentUserId() {
        try {
            Object principal = org.springframework.security.core.context.SecurityContextHolder
                    .getContext().getAuthentication().getPrincipal();
            if (principal instanceof com.atp.security.UserPrincipal up) {
                return up.getId();
            }
        } catch (Exception ignored) {
            // 非 Web 上下文
        }
        return null;
    }
}
