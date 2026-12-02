/**
 * 用例执行 - 接口层（对接后端 /api/execute/**）
 */
import request from './request'
import type { CaseExecuteResult, Result, RoundExecuteResult, StepParams } from './types'

/** 单用例调试执行；debug=true 时不落库（仅正式执行记录） */
export function executeCase(caseId: number, envId: number, debug = false): Promise<CaseExecuteResult> {
  return request
    .post<unknown, Result<CaseExecuteResult>>(`/execute/case/${caseId}`, { envId, debug }, { timeout: 120000 })
    .then((res) => res.data)
}

/** 草稿试运行入参：未保存的新用例也能调试 */
export interface CaseDraftExecuteParams {
  envId: number
  /** 仅用于读取参数化数据集；草稿态可不传 */
  caseId?: number | null
  caseName?: string
  steps: StepParams[]
  /** 是否留存调试记录，默认 true */
  persist?: boolean
}

/**
 * 草稿试运行：直接执行当前编辑态步骤，不需要先保存。
 *
 * 与 executeCase 的关键区别：不写 tb_execution（不产生执行报告、不进看板统计、
 * 不触发通知），需要留痕时只写 tb_debug_run。
 */
export function executeDraft(data: CaseDraftExecuteParams): Promise<CaseExecuteResult> {
  return request
    .post<unknown, Result<CaseExecuteResult>>('/execute/draft', data, { timeout: 120000 })
    .then((res) => res.data)
}

/** 调试运行记录摘要（列表项，不含 JSON 快照） */
export interface DebugRunSummary {
  /** 调试记录 ID —— 不是 executionId，不能用于打开执行报告 */
  debugRunId: number
  caseId: number | null
  caseName: string | null
  envId: number | null
  envName: string | null
  status: 'SUCCESS' | 'FAILED'
  totalRounds: number
  totalSteps: number
  passedSteps: number
  failedSteps: number
  durationMs: number
  draftHash: string | null
  createTime: string
}

/** 调试运行记录详情：当时的步骤定义 + 执行结果快照 */
export interface DebugRunDetail extends DebugRunSummary {
  steps: unknown[]
  result: CaseExecuteResult | null
}

/** 调试记录分页（项目隔离） */
export function getDebugRuns(params: {
  caseId?: number | null
  page?: number
  size?: number
}): Promise<{ records: DebugRunSummary[]; total: number }> {
  return request
    .get<unknown, Result<{ records: DebugRunSummary[]; total: number }>>('/execute/debug/runs', { params })
    .then((res) => res.data)
}

/** 调试记录详情（回看某次调试的完整结果） */
export function getDebugRun(debugRunId: number): Promise<DebugRunDetail | null> {
  return request
    .get<unknown, Result<DebugRunDetail | null>>(`/execute/debug/run/${debugRunId}`)
    .then((res) => res.data)
}

/** 查询用例最近一次执行记录（持久化数据，刷新不丢） */
export function getExecutionHistory(caseId: number): Promise<CaseExecuteResult | null> {
  return request
    .get<unknown, Result<CaseExecuteResult | null>>(`/execute/history/${caseId}`)
    .then((res) => res.data)
}

/**
 * 单次执行报告（Execution）。对应后端 ExecutionReportVO（Execution 头 + 轮次明细）。
 * GET /api/execute/{executionId}
 */
export interface ExecutionReport {
  executionId: number
  planId: number | null
  planName: string | null
  caseId: number
  caseName: string
  envId: number
  envName: string
  triggerType: 'MANUAL' | 'SCHEDULED' | 'CI' | 'RETRY'
  executorId: number | null
  executorName: string | null
  status: 'RUNNING' | 'SUCCESS' | 'FAILED'
  startTime: string
  endTime: string | null
  durationMs: number
  totalRounds: number
  passedRounds: number
  failedRounds: number
  rounds: RoundExecuteResult[]
}

/** 报告中心列表项（执行记录概要，对应后端未来 GET /api/execute/list） */
export interface ExecutionSummary {
  executionId: number
  planId: number | null
  planName: string | null
  caseId: number
  caseName: string
  envId: number
  envName: string
  triggerType: 'MANUAL' | 'SCHEDULED' | 'CI' | 'RETRY'
  executorName: string | null
  status: 'RUNNING' | 'SUCCESS' | 'FAILED'
  startTime: string
  durationMs: number
  totalRounds: number
  passedRounds: number
  failedRounds: number
}

export function getReportList(params: {
  page?: number
  size?: number
  keyword?: string
  status?: string
  projectId?: number | null
}): Promise<{ records: ExecutionSummary[]; total: number }> {
  return request
    .get<unknown, Result<{ records: ExecutionSummary[]; total: number }>>('/execute/list', { params })
    .then((res) => res.data)
}

export function getExecutionReport(executionId: number): Promise<ExecutionReport> {
  return request
    .get<unknown, Result<ExecutionReport>>(`/execute/${executionId}`)
    .then((res) => res.data)
}

/** 精确重试模式：重跑全部失败步骤，或只重跑指定轮次里的单个步骤 */
export type RetryMode = 'FAILED' | 'STEP'

export interface ExecutionRetryRequest {
  mode: RetryMode
  /** 轮次（从 1 起），mode=STEP 时必填 */
  roundIndex?: number
  /** 步骤下标（从 0 起，对应报告里该轮步骤数组的下标），mode=STEP 时必填 */
  stepIndex?: number
}

/**
 * 精确重试：以某次报告为模板，只对目标步骤真实发请求，其余步骤沿用原结果。
 * 返回新生成的执行记录 ID，前端据此跳转到新报告。
 */
export function retryExecution(executionId: number, data: ExecutionRetryRequest): Promise<number> {
  return request
    .post<unknown, Result<number>>(`/execute/${executionId}/retry`, data, { timeout: 120000 })
    .then((res) => res.data)
}
