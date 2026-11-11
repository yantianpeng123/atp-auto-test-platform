/**
 * 工作台统计 / 图表看板 - 接口层（对接后端 /api/dashboard/**）
 *
 * 说明：/stats 是全平台的历史工作台卡片接口；其余 5 个是 /board 看板接口，
 * 服务端按请求头 X-Project-Id 做项目隔离（request.ts 会自动注入当前项目）。
 */
import request from './request'
import type {
  BoardQuery,
  DashboardDistribution,
  DashboardRecent,
  DashboardStats,
  DashboardSummary,
  DashboardTopFailed,
  DashboardTrend,
  Result
} from './types'

/** 获取工作台统计卡片数据（全平台聚合） */
export function getDashboardStats(): Promise<DashboardStats> {
  return request
    .get<unknown, Result<DashboardStats>>('/dashboard/stats')
    .then((res) => res.data)
}

function boardParams(q: BoardQuery) {
  return { range: q.range, envId: q.envId, dim: q.dim, limit: q.limit }
}

/** KPI 概览：用例数 / 执行数 / 通过率 / 失败率 / 平均耗时 */
export function getBoardSummary(q: BoardQuery): Promise<DashboardSummary> {
  return request
    .get<unknown, Result<DashboardSummary>>('/dashboard/summary', { params: boardParams(q) })
    .then((res) => res.data)
}

/** 按天趋势：执行次数 + 通过率 */
export function getBoardTrend(q: BoardQuery): Promise<DashboardTrend[]> {
  return request
    .get<unknown, Result<DashboardTrend[]>>('/dashboard/trend', { params: boardParams(q) })
    .then((res) => res.data)
}

/** 分布：dim = env / plan / module */
export function getBoardDistribution(q: BoardQuery): Promise<DashboardDistribution[]> {
  return request
    .get<unknown, Result<DashboardDistribution[]>>('/dashboard/distribution', { params: boardParams(q) })
    .then((res) => res.data)
}

/** 失败用例 TopN */
export function getBoardTopFailed(q: BoardQuery): Promise<DashboardTopFailed[]> {
  return request
    .get<unknown, Result<DashboardTopFailed[]>>('/dashboard/topFailed', { params: boardParams(q) })
    .then((res) => res.data)
}

/** 最近执行（含进行中） */
export function getBoardRecent(q: BoardQuery): Promise<DashboardRecent[]> {
  return request
    .get<unknown, Result<DashboardRecent[]>>('/dashboard/recent', { params: boardParams(q) })
    .then((res) => res.data)
}
