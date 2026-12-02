package com.atp.module.execute.service.impl;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.common.result.PageResult;
import com.atp.module.base.entity.ApiComponent;
import com.atp.module.base.entity.ApiDefinition;
import com.atp.module.base.entity.DataGenerator;
import com.atp.module.base.generator.GeneratorEngine;
import com.atp.module.base.mapper.ApiComponentMapper;
import com.atp.module.base.mapper.DataGeneratorMapper;
import com.atp.module.base.mapper.ApiDefinitionMapper;
import com.atp.module.env.entity.TestEnv;
import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.mapper.TestEnvMapper;
import com.atp.module.env.service.TestEnvDbService;
import com.atp.module.execute.core.AssertionEngine;
import com.atp.module.execute.core.DbExecutorService;
import com.atp.module.execute.core.HttpExecutor;
import com.atp.module.execute.core.HttpResponse;
import com.atp.module.execute.core.VariableResolver;
import com.atp.module.execute.core.Variables;
import com.atp.module.execute.dto.CaseDraftExecuteRequest;
import com.atp.module.execute.dto.CaseExecuteRequest;
import com.atp.module.execute.dto.ExecutionRetryRequest;
import com.atp.module.execute.service.DebugRunService;
import com.atp.module.execute.service.ExecuteService;
import com.atp.module.execute.vo.AssertionResultVO;
import com.atp.module.execute.vo.CaseExecuteVO;
import com.atp.module.execute.vo.RoundExecuteVO;
import com.atp.module.execute.vo.StepExecuteVO;
import com.atp.module.execute.vo.ExecutionReportVO;
import com.atp.module.execute.vo.ExecutionSummaryVO;
import com.atp.module.plan.entity.TestPlan;
import com.atp.module.plan.mapper.TestPlanMapper;
import com.atp.module.user.entity.User;
import com.atp.module.user.mapper.UserMapper;
import com.atp.module.testcase.entity.DatasetItem;
import com.atp.module.testcase.entity.DatasetTemplate;
import com.atp.module.testcase.entity.TestCase;
import com.atp.module.testcase.dto.StepDTO;
import com.atp.module.testcase.mapper.CaseStepMapper;
import com.atp.module.testcase.mapper.DatasetItemMapper;
import com.atp.module.testcase.mapper.DatasetTemplateMapper;
import com.atp.module.testcase.mapper.TestCaseMapper;
import com.atp.module.testcase.vo.CaseStepVO;
import com.atp.module.base.mapper.ApiComponentStepMapper;
import com.atp.module.execute.entity.Execution;
import com.atp.module.execute.entity.ExecutionAssertion;
import com.atp.module.execute.entity.ExecutionDetail;
import com.atp.module.execute.mapper.ExecutionAssertionMapper;
import com.atp.module.execute.mapper.ExecutionDetailMapper;
import com.atp.module.execute.mapper.ExecutionMapper;
import com.atp.security.UserPrincipal;
import com.atp.module.notify.event.NotifyEvent;
import com.atp.module.notify.event.NotifyPayload;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用例执行服务实现：串行执行用例步骤，支持变量传递、断言校验、参数提取。
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class ExecuteServiceImpl implements ExecuteService {

    private final TestCaseMapper testCaseMapper;
    private final CaseStepMapper caseStepMapper;
    private final ApiDefinitionMapper apiDefinitionMapper;
    private final TestEnvMapper testEnvMapper;
    private final TestEnvDbService testEnvDbService;
    private final HttpExecutor httpExecutor;
    private final AssertionEngine assertionEngine;
    private final DatasetTemplateMapper datasetTemplateMapper;
    private final DatasetItemMapper datasetItemMapper;
    private final ExecutionMapper executionMapper;
    private final ExecutionDetailMapper executionDetailMapper;
    private final ExecutionAssertionMapper executionAssertionMapper;
    private final TestPlanMapper testPlanMapper;
    private final UserMapper userMapper;
    private final ApiComponentStepMapper componentStepMapper;
    private final ApiComponentMapper apiComponentMapper;
    private final DataGeneratorMapper dataGeneratorMapper;

    private final DbExecutorService dbExecutorService;

    private final DebugRunService debugRunService;

    private final ApplicationEventPublisher eventPublisher;

    @Override
    public CaseExecuteVO executeCase(Long caseId, CaseExecuteRequest request) {
        TestCase testCase = testCaseMapper.selectById(caseId);
        // 用例不存在时回退为「组合组件调试」：组件步骤按主步骤直接展开执行；不读数据集、执行结果不落库
        ApiComponent component = null;
        if (testCase == null) {
            component = apiComponentMapper.selectById(caseId);
            if (component == null) {
                throw new BizException(ResultCode.CASE_NOT_FOUND);
            }
        }
        boolean componentDebug = component != null;
        String caseName = componentDebug ? component.getName() : testCase.getName();

        TestEnv env = testEnvMapper.selectById(request.getEnvId());
        if (env == null) {
            throw new BizException(ResultCode.ENV_NOT_FOUND);
        }

        List<CaseStepVO> stepVOs = componentDebug
                ? componentStepMapper.selectComponentSteps(caseId)
                : caseStepMapper.selectStepsByCaseId(caseId);

        // 读取参数化数据（多行 → 多轮）；组件调试无数据集
        List<Map<String, Object>> rows = componentDebug ? List.of() : loadDatasetRows(caseId);
        int totalRounds = Math.max(1, rows.size());

        long caseStart = System.currentTimeMillis();
        RunOutcome outcome = runRounds(stepVOs, rows, env);
        long duration = System.currentTimeMillis() - caseStart;

        CaseExecuteVO vo = CaseExecuteVO.builder()
                .caseId(caseId)
                .caseName(caseName)
                .envId(env.getId())
                .totalRounds(totalRounds)
                .passedRounds(outcome.passedRounds())
                .failedRounds(outcome.failedRounds())
                .status(outcome.failedRounds() == 0 ? "SUCCESS" : "FAILED")
                .durationMs(duration)
                .rounds(outcome.rounds())
                .build();

        // ============ 持久化执行记录（头表 + 每轮每步明细 + 断言） ============
        // 调试运行不落库，仅正式「执行」才记录；组合组件调试视为调试，永不落库
        if (!componentDebug && !Boolean.TRUE.equals(request.getDebug())) {
            Long execId = persistExecution(caseId, testCase, env, vo, duration, request.getPlanId());
            vo.setExecutionId(execId);
            publishNotifyEvents(testCase.getProjectId(), vo, execId, currentUserId());
        }

        return vo;
    }

    // ==================== 草稿试运行（不写 tb_execution） ====================

    /**
     * 执行前端当前编辑态的步骤：不读库里的用例定义，未保存的新用例也能调试。
     *
     * <p>显式关闭事务（NOT_SUPPORTED）：HTTP 执行可能跑几分钟，挂在事务里会长时间占用连接，
     * 与类级事务的取舍相反；调试也不需要跨步骤回滚。
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CaseExecuteVO executeDraft(CaseDraftExecuteRequest request, Long projectId) {
        TestEnv env = testEnvMapper.selectById(request.getEnvId());
        if (env == null) {
            throw new BizException(ResultCode.ENV_NOT_FOUND);
        }
        List<CaseStepVO> stepVOs = toDraftSteps(request.getSteps());
        if (stepVOs.isEmpty()) {
            throw new BizException(ResultCode.BAD_REQUEST, "没有可执行的步骤");
        }

        // 数据集只服务「已保存用例」的多轮参数化；草稿态 caseId 为空 → 单轮
        List<Map<String, Object>> rows = request.getCaseId() == null
                ? List.of() : loadDatasetRows(request.getCaseId());

        long start = System.currentTimeMillis();
        RunOutcome outcome = runRounds(stepVOs, rows, env);
        long duration = System.currentTimeMillis() - start;

        CaseExecuteVO vo = CaseExecuteVO.builder()
                .caseId(request.getCaseId())
                .caseName(request.getCaseName())
                .envId(env.getId())
                .totalRounds(outcome.totalRounds())
                .passedRounds(outcome.passedRounds())
                .failedRounds(outcome.failedRounds())
                .status(outcome.failedRounds() == 0 ? "SUCCESS" : "FAILED")
                .durationMs(duration)
                .rounds(outcome.rounds())
                .build();

        // 只落调试表：刻意不调用 persistExecution，因此不产生执行报告、不触发通知、不进 CI 门禁
        if (!Boolean.FALSE.equals(request.getPersist())) {
            debugRunService.save(projectId, request, env, vo, stepVOs);
        }
        return vo;
    }

    /** StepDTO → CaseStepVO（草稿步骤没有数据库 id），并按 前置→主→后置 + sortOrder 稳定排序 */
    private List<CaseStepVO> toDraftSteps(List<StepDTO> dtos) {
        List<CaseStepVO> list = new ArrayList<>(dtos.size());
        int index = 0;
        for (StepDTO d : dtos) {
            index++;
            list.add(CaseStepVO.builder()
                    .apiId(d.getApiId())
                    .phase(d.getPhase() == null || d.getPhase().isBlank() ? "main" : d.getPhase())
                    .stepType(d.getStepType() == null ? 1 : d.getStepType())
                    .componentId(d.getComponentId())
                    .generatorId(d.getGeneratorId())
                    .variableName(d.getVariableName())
                    .regenEachRun(d.getRegenEachRun())
                    .dbConfigId(d.getDbConfigId())
                    .sqlText(d.getSqlText())
                    .sortOrder(d.getSortOrder() == null ? index : d.getSortOrder())
                    .stepName(d.getStepName())
                    .requestOverride(d.getRequestOverride())
                    .assertions(d.getAssertions())
                    .responseVar(d.getResponseVar())
                    .isDisabled(d.getIsDisabled() == null ? 0 : d.getIsDisabled())
                    .promoteGlobal(d.getPromoteGlobal())
                    .continueOnFail(d.getContinueOnFail())
                    .description(d.getDescription())
                    .build());
        }
        list.sort(Comparator.comparingInt((CaseStepVO s) -> phaseRank(s.getPhase()))
                .thenComparingInt(s -> s.getSortOrder() == null ? 0 : s.getSortOrder()));
        return list;
    }

    /** phase 排序权重：pre → main → post */
    private static int phaseRank(String phase) {
        if ("pre".equals(phase)) {
            return 0;
        }
        if ("post".equals(phase)) {
            return 2;
        }
        return 1;
    }

    /**
     * 执行主体：多轮循环 + 每轮重新展开步骤（executeCase 与 executeDraft 共用）。
     *
     * <p>抽方法而不是复制：草稿执行与正式执行必须走同一套语义，否则「调试通过、正式执行失败」
     * 这类问题会变得无法复现。
     */
    private RunOutcome runRounds(List<CaseStepVO> stepVOs, List<Map<String, Object>> rows, TestEnv env) {
        int totalRounds = Math.max(1, rows.size());
        List<RoundExecuteVO> rounds = new ArrayList<>();
        int passedRounds = 0;
        int failedRounds = 0;

        for (int i = 0; i < totalRounds; i++) {
            Variables variables = new Variables();
            Map<String, Object> params = new LinkedHashMap<>();
            if (i < rows.size()) {
                params = rows.get(i);
                params.forEach(variables::put);
            }
            VariableResolver resolver = new VariableResolver(variables);

            long roundStart = System.currentTimeMillis();
            List<StepExecuteVO> stepResults = new ArrayList<>();
            int passed = 0;
            int failed = 0;
            // 展开步骤（前置→主→后置，组件递归展开，跳过禁用步骤）
            List<ResolvedStep> resolved = expandSteps(stepVOs);
            for (ResolvedStep rs : resolved) {
                StepExecuteVO stepResult = executeStep(rs.step(), env, resolver, variables);
                stepResult.setComponentId(rs.ownerComponentId());
                stepResult.setParentStepId(rs.parentStepId());
                stepResult.setNestLevel(rs.nestLevel());
                stepResults.add(stepResult);
                if ("PASSED".equals(stepResult.getStatus())) {
                    passed++;
                } else {
                    failed++;
                }
            }
            long roundDuration = System.currentTimeMillis() - roundStart;
            boolean roundPassed = failed == 0;
            if (roundPassed) {
                passedRounds++;
            } else {
                failedRounds++;
            }

            rounds.add(RoundExecuteVO.builder()
                    .roundIndex(i + 1)
                    .params(params)
                    .passedSteps(passed)
                    .failedSteps(failed)
                    .status(roundPassed ? "SUCCESS" : "FAILED")
                    .durationMs(roundDuration)
                    .steps(stepResults)
                    .build());
        }
        return new RunOutcome(rounds, passedRounds, failedRounds, totalRounds);
    }

    /** 一轮或多轮执行的汇总产物 */
    private record RunOutcome(List<RoundExecuteVO> rounds, int passedRounds, int failedRounds, int totalRounds) {
    }

    // ==================== 精确重试（报告页「失败重试 / 重试该步骤」） ====================

    /**
     * 以某次执行报告为模板做精确重试：只有命中的步骤会真实发请求，其余步骤沿用原报告结果。
     *
     * <p>为什么要恢复变量池：报告明细保存的是「渲染后的请求/响应文本」，并不保存变量池本身。
     * 若直接只跑目标步骤，后续步骤里的 {@code ${var}} 会因为前序步骤没执行而解析为空。
     * 因此未重跑的步骤会按其类型，把当初写入变量池的值从历史明细中还原回去
     * （HTTP 响应对象 / 生成变量值 / SQL 结果），这样变量链与原执行完全一致。
     *
     * <p>产物是一条全新的 {@code trigger_type=RETRY} 执行记录，原报告保持只读可追溯。
     */
    @Override
    public Long retryExecution(Long executionId, ExecutionRetryRequest request) {
        Execution original = executionMapper.selectById(executionId);
        if (original == null) {
            throw new BizException(ResultCode.EXECUTION_NOT_FOUND);
        }
        String mode = request.getMode() == null ? "" : request.getMode().toUpperCase();
        if (!"FAILED".equals(mode) && !"STEP".equals(mode)) {
            throw new BizException(ResultCode.BAD_REQUEST, "重试模式仅支持 FAILED / STEP");
        }
        if (original.getCaseId() == null) {
            throw new BizException(ResultCode.BAD_REQUEST, "该执行记录未关联用例，无法重试");
        }
        TestCase testCase = testCaseMapper.selectById(original.getCaseId());
        if (testCase == null) {
            throw new BizException(ResultCode.CASE_NOT_FOUND);
        }
        TestEnv env = testEnvMapper.selectById(original.getEnvId());
        if (env == null) {
            throw new BizException(ResultCode.ENV_NOT_FOUND);
        }

        // 原报告明细 + 断言，按轮次 / 步骤序号分组
        List<ExecutionDetail> details = executionDetailMapper.selectList(new QueryWrapper<ExecutionDetail>()
                .eq("execution_id", executionId)
                .orderByAsc("round_index")
                .orderByAsc("step_index"));
        if (details.isEmpty()) {
            throw new BizException(ResultCode.BAD_REQUEST, "该报告没有步骤明细，无法重试");
        }
        List<ExecutionAssertion> assertions = executionAssertionMapper.selectList(
                new QueryWrapper<ExecutionAssertion>().eq("execution_id", executionId));
        Map<Long, List<ExecutionAssertion>> assertByDetail = assertions.stream()
                .collect(Collectors.groupingBy(ExecutionAssertion::getDetailId));

        Map<Integer, List<ExecutionDetail>> byRound = details.stream()
                .collect(Collectors.groupingBy(ExecutionDetail::getRoundIndex,
                        LinkedHashMap::new, Collectors.toList()));
        byRound.values().forEach(list -> list.sort(
                Comparator.comparingInt(d -> d.getStepIndex() == null ? 0 : d.getStepIndex())));

        // 用「当前用例定义」重新展开步骤；定义已变更时拒绝精确重试，避免步骤错位导致误发请求
        List<ResolvedStep> resolved = expandSteps(caseStepMapper.selectStepsByCaseId(original.getCaseId()));
        List<ExecutionDetail> firstRound = byRound.values().iterator().next();
        if (resolved.isEmpty() || resolved.size() != firstRound.size()) {
            throw new BizException(ResultCode.BAD_REQUEST,
                    "用例步骤已变更，无法精确重试，请使用「重新执行」");
        }
        for (int i = 0; i < resolved.size(); i++) {
            if (!Objects.equals(resolved.get(i).step().getId(), firstRound.get(i).getStepId())) {
                throw new BizException(ResultCode.BAD_REQUEST,
                        "用例步骤已变更，无法精确重试，请使用「重新执行」");
            }
        }

        // 计算本次真正要重跑的步骤集合
        Set<String> targets = new HashSet<>();
        if ("FAILED".equals(mode)) {
            for (ExecutionDetail d : details) {
                if (!"PASSED".equals(d.getStatus())) {
                    targets.add(stepKey(d.getRoundIndex(), d.getStepIndex()));
                }
            }
            if (targets.isEmpty()) {
                throw new BizException(ResultCode.BAD_REQUEST, "本次执行没有失败步骤，无需重试");
            }
        } else {
            if (request.getRoundIndex() == null || request.getStepIndex() == null) {
                throw new BizException(ResultCode.BAD_REQUEST, "单步重试必须指定 roundIndex 与 stepIndex");
            }
            String key = stepKey(request.getRoundIndex(), request.getStepIndex());
            boolean exists = details.stream()
                    .anyMatch(d -> key.equals(stepKey(d.getRoundIndex(), d.getStepIndex())));
            if (!exists) {
                throw new BizException(ResultCode.BAD_REQUEST, "指定的步骤不存在于该报告");
            }
            targets.add(key);
        }

        // 参数化数据按轮次还原（历史报告不保存轮次参数，从用例当前数据集重取）
        List<Map<String, Object>> rows = loadDatasetRows(original.getCaseId());
        long allStart = System.currentTimeMillis();
        List<RoundExecuteVO> rounds = new ArrayList<>();
        int passedRounds = 0;
        int failedRounds = 0;

        for (Map.Entry<Integer, List<ExecutionDetail>> entry : byRound.entrySet()) {
            int roundIndex = entry.getKey();
            List<ExecutionDetail> oldSteps = entry.getValue();
            Variables variables = new Variables();
            Map<String, Object> params = new LinkedHashMap<>();
            int rowIdx = roundIndex - 1;
            if (rowIdx >= 0 && rowIdx < rows.size()) {
                params = rows.get(rowIdx);
                params.forEach(variables::put);
            }
            VariableResolver resolver = new VariableResolver(variables);

            long roundStart = System.currentTimeMillis();
            List<StepExecuteVO> stepResults = new ArrayList<>();
            int passed = 0;
            int failed = 0;
            for (int si = 0; si < resolved.size(); si++) {
                ResolvedStep rs = resolved.get(si);
                ExecutionDetail old = si < oldSteps.size() ? oldSteps.get(si) : null;
                StepExecuteVO stepResult;
                if (targets.contains(stepKey(roundIndex, si))) {
                    // 命中：真实执行（HTTP / SQL / 生成变量），结果写进新报告
                    stepResult = executeStep(rs.step(), env, resolver, variables);
                    stepResult.setComponentId(rs.ownerComponentId());
                    stepResult.setParentStepId(rs.parentStepId());
                    stepResult.setNestLevel(rs.nestLevel());
                } else {
                    // 未命中：沿用原报告结果，不重复发请求；同时恢复该步骤曾写入变量池的值
                    stepResult = old == null
                            ? StepExecuteVO.builder()
                                    .stepId(rs.step().getId())
                                    .stepName(rs.step().getStepName())
                                    .sortOrder(si)
                                    .status("ERROR")
                                    .errorMsg("缺少对应的历史步骤明细")
                                    .build()
                            : toStepVO(old, assertByDetail.getOrDefault(old.getId(), List.of()));
                    if (old != null) {
                        restoreVariables(rs.step(), old, variables);
                    }
                }
                stepResults.add(stepResult);
                if ("PASSED".equals(stepResult.getStatus())) {
                    passed++;
                } else {
                    failed++;
                }
            }
            boolean roundPassed = failed == 0;
            if (roundPassed) {
                passedRounds++;
            } else {
                failedRounds++;
            }
            rounds.add(RoundExecuteVO.builder()
                    .roundIndex(roundIndex)
                    .params(params)
                    .passedSteps(passed)
                    .failedSteps(failed)
                    .status(roundPassed ? "SUCCESS" : "FAILED")
                    .durationMs(System.currentTimeMillis() - roundStart)
                    .steps(stepResults)
                    .build());
        }

        long duration = System.currentTimeMillis() - allStart;
        CaseExecuteVO vo = CaseExecuteVO.builder()
                .caseId(original.getCaseId())
                .caseName(testCase.getName())
                .envId(env.getId())
                .totalRounds(rounds.size())
                .passedRounds(passedRounds)
                .failedRounds(failedRounds)
                .status(failedRounds == 0 ? "SUCCESS" : "FAILED")
                .durationMs(duration)
                .rounds(rounds)
                .build();

        Long newExecutionId = persistExecution(original.getCaseId(), testCase, env, vo,
                duration, original.getPlanId(), "RETRY");
        publishNotifyEvents(testCase.getProjectId(), vo, newExecutionId, currentUserId());
        return newExecutionId;
    }

    /** 报告里唯一定位一个步骤的键：轮次#步骤下标 */
    private String stepKey(Integer roundIndex, Integer stepIndex) {
        return roundIndex + "#" + stepIndex;
    }

    /**
     * 沿用历史步骤时恢复其写入变量池的值，保证后续被重跑步骤的 {@code ${var}} 依赖链不断。
     * 与 executeStep 中三类步骤写变量的逻辑一一对应。
     */
    private void restoreVariables(CaseStepVO step, ExecutionDetail d, Variables variables) {
        Integer type = step.getStepType() == null ? 1 : step.getStepType();
        if (type == 3) {
            if (StringUtils.hasText(step.getVariableName()) && d.getResponseBody() != null) {
                variables.put(step.getVariableName(), d.getResponseBody());
            }
            return;
        }
        String var = step.getResponseVar();
        if (!StringUtils.hasText(var)) {
            return;
        }
        if (type == 1) {
            Map<String, Object> respData = new LinkedHashMap<>();
            respData.put("status", d.getStatusCode());
            respData.put("header", parseObject(d.getResponseHeaders()));
            respData.put("body", d.getResponseBody());
            variables.put(var, respData);
        } else if (type == 4) {
            JSONObject trace = parseObject(d.getResponseBody());
            boolean isQuery = trace != null
                    && Boolean.parseBoolean(String.valueOf(trace.get("query")));
            Object value;
            if (isQuery) {
                value = JSONUtil.toJsonStr(trace.get("rows"));
            } else {
                Map<String, Object> affected = new LinkedHashMap<>();
                affected.put("affectedRows", trace == null ? 0 : trace.get("affectedRows"));
                affected.put("generatedKeys", trace == null ? List.of() : trace.get("generatedKeys"));
                value = JSONUtil.toJsonStr(affected);
            }
            variables.put(var, value);
        }
    }

    /** 把一条历史明细（含断言）还原为步骤结果 VO */
    private StepExecuteVO toStepVO(ExecutionDetail d, List<ExecutionAssertion> ads) {
        List<AssertionResultVO> assertResults = (ads == null ? List.of()
                : ads.stream().map(a -> AssertionResultVO.builder()
                        .type(a.getType())
                        .path(a.getPath())
                        .label(a.getLabel())
                        .operator(a.getOperator())
                        .expected(a.getExpected())
                        .actual(a.getActual())
                        .passed(a.getPassed() != null && a.getPassed() == 1)
                        .message(a.getMessage())
                        .build()).toList());
        return StepExecuteVO.builder()
                .stepId(d.getStepId())
                .stepName(d.getStepName())
                .sortOrder(d.getStepIndex())
                .method(d.getMethod())
                .url(d.getUrl())
                .requestHeaders(d.getRequestHeaders())
                .requestBody(d.getRequestBody())
                .statusCode(d.getStatusCode())
                .responseHeaders(d.getResponseHeaders())
                .responseBody(d.getResponseBody())
                .status(d.getStatus())
                .errorMsg(d.getErrorMsg())
                .durationMs(d.getDurationMs())
                .assertResults(assertResults)
                .build();
    }

    private List<Map<String, Object>> loadDatasetRows(Long caseId) {
        List<DatasetTemplate> templates = datasetTemplateMapper.selectList(
                new QueryWrapper<DatasetTemplate>().eq("case_id", caseId));
        if (templates == null || templates.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DatasetTemplate template : templates) {
            List<DatasetItem> items = datasetItemMapper.selectList(
                    new QueryWrapper<DatasetItem>()
                            .eq("template_id", template.getId())
                            .orderByAsc("sort_order"));
            for (DatasetItem item : items) {
                if (item.getData() == null || item.getData().isBlank()) {
                    continue;
                }
                try {
                    JSONObject data = JSONUtil.parseObj(item.getData());
                    rows.add(data);
                } catch (Exception ignored) {
                    // 忽略非法 JSON
                }
            }
        }
        return rows;
    }

    private StepExecuteVO executeStep(CaseStepVO stepVO, TestEnv env,
                                      VariableResolver resolver, Variables variables) {
        long start = System.currentTimeMillis();
        StepExecuteVO.StepExecuteVOBuilder builder = StepExecuteVO.builder()
                .stepId(stepVO.getId())
                .stepName(stepVO.getStepName())
                .sortOrder(stepVO.getSortOrder())
                .method(stepVO.getApiMethod())
                .status("ERROR");

        // 生成变量步骤（stepType=3）：不发起 HTTP 请求，生成值直接写入变量池
        Integer stepType = stepVO.getStepType() != null ? stepVO.getStepType() : 1;
        if (stepType == 3) {
            return generateVariable(stepVO, variables, builder, start);
        }

        // 数据库SQL步骤（stepType=4）：不发起 HTTP 请求，直连 SUT 库执行通用 SQL
        if (stepType == 4) {
            return executeSqlStep(stepVO, resolver, variables, builder, start);
        }

        try {
            ApiDefinition api = apiDefinitionMapper.selectById(stepVO.getApiId());
            if (api == null) {
                return builder.errorMsg("接口不存在或已被删除").durationMs(System.currentTimeMillis() - start).build();
            }

            String method = api.getMethod() == null ? "GET" : api.getMethod().toUpperCase();
            String path = resolver.resolve(api.getPath());

            // 合并请求头（环境 -> 接口 -> 步骤覆盖），并做变量替换
            Map<String, String> headers = mergeHeaders(env, api, stepVO.getRequestOverride());
            headers.replaceAll((k, v) -> resolver.resolve(v));

            // 合并请求体（接口默认 body + 步骤覆盖 body），并做变量替换
            JSONObject body = mergeBody(api, stepVO.getRequestOverride());
            resolveJsonValues(body, resolver);

            // 拼接 URL
            String baseUrl = env.getBaseUrl() == null ? "" : env.getBaseUrl();
            String url = (path != null && path.startsWith("http")) ? path : baseUrl + (path == null ? "" : path);

            // GET / DELETE 请求体转 query 参数；其余作为 JSON body
            String bodyStr = null;
            if (!body.isEmpty()) {
                if ("GET".equals(method)) {
                    url = appendQuery(url, body);
                } else {
                    bodyStr = body.toString();
                }
                if("DELETE".equals(method)){
                    for (Map.Entry<String, Object> e : body.entrySet()) {
                        String query =e.getValue() == null ? "" : String.valueOf(e.getValue());
                        url=url+"/"+query;
                    }

                }
            }

            builder.method(method)
                    .url(url)
                    .requestHeaders(JSONUtil.toJsonStr(headers))
                    .requestBody(bodyStr);

            HttpResponse resp = httpExecutor.execute(method, url, headers, bodyStr);
            builder.statusCode(resp.getStatusCode())
                    .responseHeaders(resp.getHeaders() == null ? null : JSONUtil.toJsonStr(resp.getHeaders()))
                    .responseBody(resp.getBody())
                    .durationMs(resp.getDurationMs());

            if (!resp.isSuccess()) {
                return builder.errorMsg(resp.getError()).status("ERROR").build();
            }

            // 保存响应变量（完整响应：status/header/body）
            if (StringUtils.hasText(stepVO.getResponseVar())) {
                Map<String, Object> respData = new LinkedHashMap<>();
                respData.put("status", resp.getStatusCode());
                respData.put("header", resp.getHeaders());
                respData.put("body", resp.getBody());
                variables.put(stepVO.getResponseVar(), respData);
            }

            // 断言
            List<AssertionResultVO> assertResults = runAssertions(stepVO.getAssertions(),
                    resp.getStatusCode(), resp.getHeaders(), resp.getBody(), resp.getDurationMs(),
                    resolver, variables);
            builder.assertResults(assertResults);

            boolean allPassed = assertResults.stream().allMatch(AssertionResultVO::getPassed);
            builder.status(allPassed ? "PASSED" : "FAILED");
            return builder.build();
        } catch (Exception e) {
            return builder.errorMsg(e.getMessage()).durationMs(System.currentTimeMillis() - start).build();
        }
    }

    /**
     * 生成变量步骤（stepType=3）：执行数据生成器，把结果写入变量池，供后续步骤以 {@code ${name}} 引用。
     *
     * <p>与 HTTP 步骤的差异：没有 statusCode / 响应头，报告里用 {@code method=GEN}、
     * {@code url=generator://<type>} 标识，生成值放在 responseBody 便于追溯。
     *
     * <p><strong>关于 regenEachRun</strong>：变量池每轮执行前新建，因此这里每轮都会重新生成。
     * 「跨轮复用同一个值」的语义尚未实现——{@code regen_each_run} 列已落库但不参与此处判断。
     */
    private StepExecuteVO generateVariable(CaseStepVO stepVO, Variables variables,
                                           StepExecuteVO.StepExecuteVOBuilder builder, long start) {
        try {
            if (stepVO.getGeneratorId() == null) {
                return builder.status("ERROR").errorMsg("生成变量步骤未配置数据生成器")
                        .durationMs(System.currentTimeMillis() - start).build();
            }
            DataGenerator generator = dataGeneratorMapper.selectById(stepVO.getGeneratorId());
            if (generator == null) {
                return builder.status("ERROR").errorMsg("数据生成器不存在或已被删除")
                        .durationMs(System.currentTimeMillis() - start).build();
            }
            String varName = stepVO.getVariableName();
            if (varName == null || varName.isBlank()) {
                return builder.status("ERROR").errorMsg("生成变量步骤未配置变量名")
                        .durationMs(System.currentTimeMillis() - start).build();
            }
            String value = GeneratorEngine.generate(generator.getType(),
                    GeneratorEngine.parseParams(generator.getParams()));
            variables.put(varName, value);

            JSONObject trace = JSONUtil.createObj()
                    .set("generator", generator.getName())
                    .set("type", generator.getType())
                    .set("variable", varName);
            return builder
                    .method("GEN")
                    .url("generator://" + (generator.getType() == null ? "UNKNOWN" : generator.getType()))
                    .requestBody(trace.toStringPretty())
                    .responseBody(value)
                    .status("PASSED")
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
        } catch (Exception e) {
            return builder.status("ERROR").errorMsg(e.getMessage())
                    .durationMs(System.currentTimeMillis() - start).build();
        }
    }

    /**
     * 数据库SQL步骤（stepType=4）：直连「环境配置的 SUT 库」执行通用 SQL（SELECT/INSERT/UPDATE/DELETE 等），
     * 把结果写入执行明细，并可选写入响应变量供后续步骤引用。
     *
     * <p>与 HTTP / 生成变量步骤的差异：没有 statusCode / 响应头，报告里用 {@code method=SQL}、
     * {@code url=db://<库名>} 标识；查询结果与影响行数放在 responseBody 便于追溯。
     */
    private StepExecuteVO executeSqlStep(CaseStepVO stepVO, VariableResolver resolver,
                                        Variables variables, StepExecuteVO.StepExecuteVOBuilder builder, long start) {
        try {
            String dbConfigId = stepVO.getDbConfigId();
            String rawSql = stepVO.getSqlText();
            if (!StringUtils.hasText(dbConfigId)) {
                return builder.status("ERROR").errorMsg("数据库SQL步骤未选择数据库配置")
                        .durationMs(System.currentTimeMillis() - start).build();
            }
            if (!StringUtils.hasText(rawSql)) {
                return builder.status("ERROR").errorMsg("数据库SQL步骤未配置 SQL 语句")
                        .durationMs(System.currentTimeMillis() - start).build();
            }

            // 从 tb_test_env_db 按 dbConfigId 查出目标库配置（id 全局唯一，不再依赖运行时环境）
            TestEnvDb cfg = testEnvDbService.getById(dbConfigId);
            if (cfg == null) {
                return builder.status("ERROR")
                        .errorMsg("未找到对应的数据库配置（dbConfigId=" + dbConfigId + "），请检查环境配置")
                        .durationMs(System.currentTimeMillis() - start).build();
            }

            // 变量替换（${var}）→ 实际 SQL
            String sql = resolver.resolve(rawSql);
            DbExecutorService.SqlExecuteResult result = dbExecutorService.executeSql(cfg, sql);

            // 写入响应变量（供后续步骤引用）
            if (StringUtils.hasText(stepVO.getResponseVar())) {
                String varValue = result.isQuery()
                        ? JSONUtil.toJsonStr(result.getRows())
                        : JSONUtil.toJsonStr(java.util.Map.of(
                        "affectedRows", result.getAffectedRows(),
                        "generatedKeys", result.getGeneratedKeys()));
                variables.put(stepVO.getResponseVar(), varValue);
            }

            JSONObject trace = JSONUtil.createObj()
                    .set("dbConfigId", dbConfigId)
                    .set("dbName", result.getDbName())
                    .set("sql", sql)
                    .set("query", result.isQuery())
                    .set("affectedRows", result.getAffectedRows())
                    .set("generatedKeys", result.getGeneratedKeys())
                    .set("rows", result.getRows());
            return builder
                    .method("SQL")
                    .url("db://" + (result.getDbName() != null ? result.getDbName() : dbConfigId))
                    .requestBody(sql)
                    .responseBody(trace.toStringPretty())
                    .status("PASSED")
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
        } catch (BizException e) {
            return builder.status("ERROR").errorMsg(e.getMessage())
                    .durationMs(System.currentTimeMillis() - start).build();
        } catch (Exception e) {
            return builder.status("ERROR").errorMsg(e.getMessage())
                    .durationMs(System.currentTimeMillis() - start).build();
        }
    }

    // ==================== 步骤展开（前置/后置 + 组合组件） ====================

    /** 组合组件最大嵌套深度，防止无限递归 */
    private static final int MAX_COMPONENT_DEPTH = 10;

    /** 展开后的可执行步骤：携带嵌套层级、父步骤、所属组件 */
    private record ResolvedStep(CaseStepVO step, int nestLevel, Long parentStepId, Long ownerComponentId) {
    }

    /** 将用例步骤列表展开为「实际执行步骤」序列：前置→主→后置顺序已在 SQL 中保证，这里负责组件递归展开与禁用跳过 */
    private List<ResolvedStep> expandSteps(List<CaseStepVO> stepVOs) {
        List<ResolvedStep> out = new ArrayList<>();
        for (CaseStepVO s : stepVOs) {
            expandOne(s, 0, null, null, out);
        }
        return out;
    }

    private void expandOne(CaseStepVO step, int depth, Long parentStepId, Long ownerComponentId, List<ResolvedStep> out) {
        // 跳过禁用步骤
        if (step.getIsDisabled() != null && step.getIsDisabled() == 1) {
            return;
        }
        if (depth > MAX_COMPONENT_DEPTH) {
            throw new BizException(ResultCode.BAD_REQUEST, "组合组件嵌套层级过深");
        }
        Integer stepType = step.getStepType() != null ? step.getStepType() : 1;
        if (stepType == 2 && step.getComponentId() != null) {
            // 组合组件：递归展开其子步骤，父步骤为本容器步骤，所属组件为本组件
            List<CaseStepVO> children = componentStepMapper.selectComponentSteps(step.getComponentId());
            for (CaseStepVO child : children) {
                expandOne(child, depth + 1, step.getId(), step.getComponentId(), out);
            }
            return;
        }
        out.add(new ResolvedStep(step, depth, parentStepId, ownerComponentId));
    }

    // ==================== 断言 / 提取 ====================

    private List<AssertionResultVO> runAssertions(String assertionsJson, int statusCode,
                                                  Map<String, String> respHeaders, String respBody,
                                                  long durationMs, VariableResolver resolver,
                                                  Variables variables) {
        List<AssertionResultVO> results = new ArrayList<>();
        if (assertionsJson == null || assertionsJson.isBlank()) {
            return results;
        }
        for (Map<String, Object> assertion : parseArray(assertionsJson)) {
            // enabled=false 的断言直接跳过：不进结果、不落库
            if (!isAssertionEnabled(assertion)) {
                continue;
            }
            resolveExpectation(assertion, "expected", resolver);
            resolveExpectation(assertion, "expected2", resolver);

            AssertionResultVO result = assertionEngine.evaluate(
                    assertion, statusCode, respHeaders, respBody, durationMs);
            results.add(result);

            // saveAs：断言通过才写变量池，不通过时变量不存在（避免后续步骤拿到脏值）
            saveAssertionVariable(assertion, result, variables);
        }
        return results;
    }

    /** 期望值支持 ${var} 引用 */
    private void resolveExpectation(Map<String, Object> assertion, String key, VariableResolver resolver) {
        Object value = assertion.get(key);
        if (value != null) {
            assertion.put(key, resolver.resolve(String.valueOf(value)));
        }
    }

    private boolean isAssertionEnabled(Map<String, Object> assertion) {
        Object enabled = assertion.get("enabled");
        if (enabled == null) {
            return true;
        }
        if (enabled instanceof Boolean b) {
            return b;
        }
        return !"false".equalsIgnoreCase(String.valueOf(enabled));
    }

    private void saveAssertionVariable(Map<String, Object> assertion, AssertionResultVO result,
                                       Variables variables) {
        Object saveAs = assertion.get("saveAs");
        if (saveAs == null || String.valueOf(saveAs).isBlank()) {
            return;
        }
        if (Boolean.TRUE.equals(result.getPassed())) {
            variables.put(String.valueOf(saveAs).trim(), result.getActual());
        }
    }

    // ==================== 请求合并 ====================

    private Map<String, String> mergeHeaders(TestEnv env, ApiDefinition api, String requestOverride) {
        Map<String, String> headers = new LinkedHashMap<>();
        putAllString(headers, parseObject(env.getHeaders()));
        putAllString(headers, parseObject(api.getHeaders()));
        putAllString(headers, overrideObject(requestOverride, "headers"));
        return headers;
    }

    private JSONObject mergeBody(ApiDefinition api, String requestOverride) {
        JSONObject body = parseObject(api.getBody());
        if (body == null) {
            body = new JSONObject();
        }
        JSONObject overrideBody = overrideObject(requestOverride, "body");
        if (overrideBody != null && !overrideBody.isEmpty()) {
            body.putAll(overrideBody);
        }
        return body;
    }

    private void putAllString(Map<String, String> target, JSONObject obj) {
        if (obj == null) {
            return;
        }
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            Object v = e.getValue();
            target.put(e.getKey(), v == null ? "" : String.valueOf(v));
        }
    }

    private JSONObject overrideObject(String requestOverride, String key) {
        JSONObject obj = parseObject(requestOverride);
        if (obj == null) {
            return null;
        }
        Object value = obj.get(key);
        return value instanceof JSONObject jo ? jo : null;
    }

    private void resolveJsonValues(JSONObject obj, VariableResolver resolver) {
        if (obj == null) {
            return;
        }
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String s) {
                e.setValue(resolver.resolve(s));
            } else if (v instanceof JSONObject jo) {
                resolveJsonValues(jo, resolver);
            } else if (v instanceof JSONArray ja) {
                resolveJsonArray(ja, resolver);
            }
        }
    }

    private void resolveJsonArray(JSONArray arr, VariableResolver resolver) {
        for (int i = 0; i < arr.size(); i++) {
            Object v = arr.get(i);
            if (v instanceof String s) {
                arr.set(i, resolver.resolve(s));
            } else if (v instanceof JSONObject jo) {
                resolveJsonValues(jo, resolver);
            } else if (v instanceof JSONArray ja) {
                resolveJsonArray(ja, resolver);
            }
        }
    }

    private String appendQuery(String url, JSONObject body) {


        StringBuilder q = new StringBuilder();
        for (Map.Entry<String, Object> e : body.entrySet()) {
            if (!q.isEmpty()) {
                q.append('&');
            }
            String value = e.getValue() == null ? "" : String.valueOf(e.getValue());
            q.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        }
        if (q.isEmpty()) {
            return url;
        }
        String sep = url.contains("?") ? "&" : "?";
        return url + sep + q;
    }

    // ==================== JSON 解析工具 ====================

    private JSONObject parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSONUtil.parseObj(json);
        } catch (Exception e) {
            return null;
        }
    }

    private List<Map<String, Object>> parseArray(String json) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return list;
        }
        try {
            JSONArray arr = JSONUtil.parseArray(json);
            for (Object o : arr) {
                if (o instanceof JSONObject jo) {
                    list.add(jo);
                }
            }
        } catch (Exception ignored) {
            // 非法 JSON 忽略，返回空列表
        }
        return list;
    }

    // ==================== 执行记录持久化 ====================

    /** 将一次执行结果落库：头表 + 每轮每步明细 + 每条断言 */
    private Long persistExecution(Long caseId, TestCase testCase, TestEnv env,
                                   CaseExecuteVO vo, long duration, Long planId) {
        return persistExecution(caseId, testCase, env, vo, duration, planId,
                planId != null ? "SCHEDULED" : "MANUAL");
    }

    /** 可指定触发类型的落库重载（精确重试写 RETRY，便于在报告中心区分） */
    private Long persistExecution(Long caseId, TestCase testCase, TestEnv env,
                                   CaseExecuteVO vo, long duration, Long planId, String triggerType) {
        LocalDateTime start = LocalDateTime.now();
        Execution exec = new Execution();
        exec.setProjectId(testCase.getProjectId());
        exec.setPlanId(planId);
        exec.setCaseId(caseId);
        exec.setCaseName(testCase.getName());
        exec.setEnvId(env.getId());
        exec.setEnvName(env.getName());
        exec.setTriggerType(triggerType);
        exec.setExecutorId(currentUserId());
        exec.setStatus(vo.getStatus());
        exec.setTotalRounds(vo.getTotalRounds());
        exec.setPassedRounds(vo.getPassedRounds());
        exec.setFailedRounds(vo.getFailedRounds());

        int totalSteps = 0, passedSteps = 0, failedSteps = 0;
        for (RoundExecuteVO r : vo.getRounds()) {
            totalSteps += r.getSteps().size();
            passedSteps += r.getPassedSteps();
            failedSteps += r.getFailedSteps();
        }
        exec.setTotalSteps(totalSteps);
        exec.setPassedSteps(passedSteps);
        exec.setFailedSteps(failedSteps);
        exec.setDurationMs(duration);
        exec.setStartTime(start);
        exec.setEndTime(LocalDateTime.now());
        executionMapper.insert(exec);

        for (RoundExecuteVO round : vo.getRounds()) {
            for (int si = 0; si < round.getSteps().size(); si++) {
                StepExecuteVO s = round.getSteps().get(si);
                ExecutionDetail d = new ExecutionDetail();
                d.setExecutionId(exec.getId());
                d.setCaseId(caseId);
                d.setRoundIndex(round.getRoundIndex());
                d.setStepIndex(si);
                d.setStepId(s.getStepId());
                d.setComponentId(s.getComponentId());
                d.setParentStepId(s.getParentStepId());
                d.setNestLevel(s.getNestLevel() != null ? s.getNestLevel() : 0);
                d.setStepName(s.getStepName());
                d.setMethod(s.getMethod());
                d.setUrl(s.getUrl());
                d.setRequestHeaders(s.getRequestHeaders());
                d.setRequestBody(s.getRequestBody());
                d.setResponseHeaders(s.getResponseHeaders());
                d.setResponseBody(s.getResponseBody());
                d.setStatusCode(s.getStatusCode());
                d.setStatus(s.getStatus());
                d.setErrorMsg(s.getErrorMsg());
                d.setDurationMs(s.getDurationMs());
                executionDetailMapper.insert(d);

                if (s.getAssertResults() != null) {
                    for (AssertionResultVO a : s.getAssertResults()) {
                        ExecutionAssertion ea = new ExecutionAssertion();
                        ea.setExecutionId(exec.getId());
                        ea.setDetailId(d.getId());
                        ea.setRoundIndex(round.getRoundIndex());
                        ea.setStepIndex(si);
                        ea.setType(a.getType());
                        ea.setPath(a.getPath());
                        ea.setLabel(a.getLabel());
                        ea.setOperator(a.getOperator());
                        ea.setExpected(a.getExpected());
                        ea.setActual(a.getActual());
                        ea.setPassed(a.getPassed() != null && a.getPassed() ? 1 : 0);
                        ea.setMessage(a.getMessage());
                        executionAssertionMapper.insert(ea);
                    }
                }
            }
        }
        return exec.getId();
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

    // ==================== 执行完成通知事件 ====================

    /**
     * 执行记录落库后发布通知事件：始终发布 EXEC_DONE，失败时追加 EXEC_FAIL。
     * 事件在 executeCase 的事务提交后、由 NotifyEventListener 异步派发，主流程零阻塞。
     */
    private void publishNotifyEvents(Long projectId, CaseExecuteVO vo, Long executionId, Long executorId) {
        String linkUrl = "/execution/" + executionId;
        String executorName = null;
        if (executorId != null) {
            User user = userMapper.selectById(executorId);
            if (user != null) {
                executorName = user.getUsername();
            }
        }
        eventPublisher.publishEvent(new NotifyEvent(this,
                buildPayload(projectId, "EXEC_DONE", vo, executionId, executorId, executorName, linkUrl)));
        if ("FAILED".equals(vo.getStatus())) {
            eventPublisher.publishEvent(new NotifyEvent(this,
                    buildPayload(projectId, "EXEC_FAIL", vo, executionId, executorId, executorName, linkUrl)));
        }
    }

    private NotifyPayload buildPayload(Long projectId, String event, CaseExecuteVO vo,
                                      Long executionId, Long executorId, String executorName, String linkUrl) {
        NotifyPayload p = new NotifyPayload();
        p.setProjectId(projectId);
        p.setEvent(event);
        p.setExecutionId(executionId);
        p.setCaseName(vo.getCaseName());
        p.setStatus(vo.getStatus());
        p.setTotalRounds(vo.getTotalRounds());
        p.setPassedRounds(vo.getPassedRounds());
        p.setFailedRounds(vo.getFailedRounds());
        p.setExecutorId(executorId);
        p.setExecutorName(executorName);
        p.setLinkUrl(linkUrl);
        return p;
    }

    // ==================== 历史查询 / 报告 ====================

    @Override
    @Transactional(readOnly = true)
    public CaseExecuteVO getLatestExecution(Long caseId) {
        Execution exec = executionMapper.selectOne(new QueryWrapper<Execution>()
                .eq("case_id", caseId)
                .orderByDesc("create_time")
                .last("LIMIT 1"));
        if (exec == null) {
            return null;
        }
        List<RoundExecuteVO> rounds = buildRounds(exec.getId());
        return CaseExecuteVO.builder()
                .caseId(exec.getCaseId())
                .caseName(exec.getCaseName())
                .envId(exec.getEnvId())
                .totalRounds(exec.getTotalRounds())
                .passedRounds(exec.getPassedRounds())
                .failedRounds(exec.getFailedRounds())
                .status(exec.getStatus())
                .durationMs(exec.getDurationMs())
                .rounds(rounds)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public ExecutionReportVO getExecutionReport(Long id) {
        Execution exec = executionMapper.selectById(id);
        if (exec == null) {
            throw new BizException(ResultCode.EXECUTION_NOT_FOUND);
        }
        List<RoundExecuteVO> rounds = buildRounds(exec.getId());

        String planName = null;
        if (exec.getPlanId() != null) {
            TestPlan plan = testPlanMapper.selectById(exec.getPlanId());
            planName = plan == null ? null : plan.getName();
        }
        String executorName = null;
        if (exec.getExecutorId() != null) {
            User user = userMapper.selectById(exec.getExecutorId());
            executorName = user == null ? null : user.getUsername();
        }

        return ExecutionReportVO.builder()
                .executionId(exec.getId())
                .planId(exec.getPlanId())
                .planName(planName)
                .caseId(exec.getCaseId())
                .caseName(exec.getCaseName())
                .envId(exec.getEnvId())
                .envName(exec.getEnvName())
                .triggerType(exec.getTriggerType())
                .executorId(exec.getExecutorId())
                .executorName(executorName)
                .status(exec.getStatus())
                .startTime(exec.getStartTime())
                .endTime(exec.getEndTime())
                .durationMs(exec.getDurationMs())
                .totalRounds(exec.getTotalRounds())
                .passedRounds(exec.getPassedRounds())
                .failedRounds(exec.getFailedRounds())
                .rounds(rounds)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ExecutionSummaryVO> getReportPage(Long projectId, String keyword, String status,
                                                       long page, long size) {
        Page<Execution> p = new Page<>(page, size);
        QueryWrapper<Execution> qw = new QueryWrapper<>();
        if (projectId != null) {
            qw.eq("project_id", projectId);
        }
        if (status != null && !status.isBlank()) {
            qw.eq("status", status);
        }
        if (keyword != null && !keyword.isBlank()) {
            // 用例名模糊 OR 所属计划名模糊（先按计划名查 planId 集合）
            List<Long> planIds = testPlanMapper.selectList(
                    new QueryWrapper<TestPlan>().like("name", keyword))
                    .stream().map(TestPlan::getId).toList();
            qw.and(w -> {
                w.like("case_name", keyword);
                if (!planIds.isEmpty()) {
                    w.or().in("plan_id", planIds);
                }
            });
        }
        qw.orderByDesc("start_time");
        Page<Execution> result = executionMapper.selectPage(p, qw);

        List<Execution> records = result.getRecords();
        // 批量查计划名与执行人名，避免 N+1
        Map<Long, String> planNameMap = records.stream()
                .map(Execution::getPlanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet())
                .stream()
                .map(testPlanMapper::selectById)
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(TestPlan::getId, TestPlan::getName, (a, b) -> a));
        Map<Long, String> userNameMap = records.stream()
                .map(Execution::getExecutorId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet())
                .stream()
                .map(userMapper::selectById)
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(User::getId, User::getUsername, (a, b) -> a));

        List<ExecutionSummaryVO> vos = new ArrayList<>();
        for (Execution exec : records) {
            vos.add(ExecutionSummaryVO.builder()
                    .executionId(exec.getId())
                    .planId(exec.getPlanId())
                    .planName(exec.getPlanId() == null ? null : planNameMap.get(exec.getPlanId()))
                    .caseId(exec.getCaseId())
                    .caseName(exec.getCaseName())
                    .envId(exec.getEnvId())
                    .envName(exec.getEnvName())
                    .triggerType(exec.getTriggerType())
                    .executorName(exec.getExecutorId() == null ? null : userNameMap.get(exec.getExecutorId()))
                    .status(exec.getStatus())
                    .startTime(exec.getStartTime())
                    .durationMs(exec.getDurationMs())
                    .totalRounds(exec.getTotalRounds())
                    .passedRounds(exec.getPassedRounds())
                    .failedRounds(exec.getFailedRounds())
                    .build());
        }
        return PageResult.<ExecutionSummaryVO>builder()
                .records(vos)
                .total(result.getTotal())
                .page(result.getCurrent())
                .size(result.getSize())
                .build();
    }

    /** 将一次执行的明细（detail + assertion）组装为按轮次分组的步骤列表 */
    private List<RoundExecuteVO> buildRounds(Long executionId) {
        List<ExecutionDetail> details = executionDetailMapper.selectList(new QueryWrapper<ExecutionDetail>()
                .eq("execution_id", executionId)
                .orderByAsc("round_index")
                .orderByAsc("step_index"));
        List<ExecutionAssertion> assertions = executionAssertionMapper.selectList(
                new QueryWrapper<ExecutionAssertion>().eq("execution_id", executionId));

        Map<Long, List<ExecutionAssertion>> assertByDetail = assertions.stream()
                .collect(Collectors.groupingBy(ExecutionAssertion::getDetailId));

        Map<Integer, List<StepExecuteVO>> stepsByRound = new LinkedHashMap<>();
        Map<Integer, Integer> roundPassed = new HashMap<>();
        Map<Integer, Integer> roundFailed = new HashMap<>();
        Map<Integer, Long> roundDuration = new HashMap<>();

        for (ExecutionDetail d : details) {
            StepExecuteVO step = toStepVO(d, assertByDetail.get(d.getId()));
            stepsByRound.computeIfAbsent(d.getRoundIndex(), k -> new ArrayList<>()).add(step);
            if ("PASSED".equals(d.getStatus())) {
                roundPassed.merge(d.getRoundIndex(), 1, Integer::sum);
            } else {
                roundFailed.merge(d.getRoundIndex(), 1, Integer::sum);
            }
            roundDuration.merge(d.getRoundIndex(), d.getDurationMs() == null ? 0L : d.getDurationMs(), Long::sum);
        }

        List<RoundExecuteVO> rounds = new ArrayList<>();
        stepsByRound.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            int idx = e.getKey();
            List<StepExecuteVO> steps = e.getValue();
            int passed = roundPassed.getOrDefault(idx, 0);
            int failed = roundFailed.getOrDefault(idx, 0);
            rounds.add(RoundExecuteVO.builder()
                    .roundIndex(idx)
                    .params(new LinkedHashMap<>())
                    .passedSteps(passed)
                    .failedSteps(failed)
                    .status(failed == 0 ? "SUCCESS" : "FAILED")
                    .durationMs(roundDuration.getOrDefault(idx, 0L))
                    .steps(steps)
                    .build());
        });
        return rounds;
    }
}
