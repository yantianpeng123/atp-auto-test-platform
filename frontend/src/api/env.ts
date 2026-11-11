/**
 * 测试环境 - 接口层（对接后端 /api/env/**）
 */
import request from './request'
import type {
  DbConfig,
  DbConfigInfo,
  EnvCreateParams,
  EnvInfo,
  EnvQuery,
  EnvUpdateParams,
  PageResult,
  Result
} from './types'

/** 环境分页查询 */
export function getEnvList(query: EnvQuery): Promise<PageResult<EnvInfo>> {
  return request
    .get<unknown, Result<PageResult<EnvInfo>>>('/env/list', { params: query })
    .then((res) => res.data)
}

/** 新增环境 */
export function createEnv(data: EnvCreateParams): Promise<null> {
  return request.post<unknown, Result<null>>('/env', data).then((res) => res.data)
}

/** 编辑环境 */
export function updateEnv(data: EnvUpdateParams): Promise<null> {
  return request.put<unknown, Result<null>>('/env', data).then((res) => res.data)
}

/** 删除环境 */
export function deleteEnv(id: number): Promise<null> {
  return request.delete<unknown, Result<null>>(`/env/${id}`).then((res) => res.data)
}

/**
 * 测试数据库连接：返回 true=成功，false=失败。
 * 编辑已有配置且未改动密码时，传 id + 空密码，由服务端取回已存密文解密后测试。
 */
export function testDbConnection(data: DbConfig): Promise<boolean> {
  return request
    .post<unknown, Result<boolean>>('/env/test-connection', data)
    .then((res) => res.data)
}

/**
 * 查询数据库配置列表（来自 tb_test_env_db）。
 * - 按项目：供 SQL 步骤选库下拉；
 * - 传 envId：仅该环境，供环境编辑回填。
 */
export function getEnvDbConfigs(projectId: number, envId?: number): Promise<DbConfigInfo[]> {
  return request
    .get<unknown, Result<DbConfigInfo[]>>('/env/db-configs', { params: { projectId, envId } })
    .then((res) => res.data)
}
