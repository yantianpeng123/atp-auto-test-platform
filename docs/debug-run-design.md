# 草稿调试（Draft Run）与调试留痕设计

> 状态：已实现（2026-12-02）
> 相关代码：`module/execute/{controller,service,dto,vo,entity,mapper,core}`
> 相关表：`tb_debug_run`（新增，与 `tb_execution` 完全隔离）

## 1. 要解决的两个问题

1. **调试必须先保存。** 原 `handleDebug` 走 `POST /api/execute/case/{caseId}`，后端从数据库读步骤，
   因此新建用例或改完没保存就无法调试。§3 的两套方案里选了「新开草稿执行接口」，因为
   「调试前自动保存」会触发 `replaceSteps` 全删全建 → step id 全变 → 历史报告的「单步精确重试」永久失效。
2. **调试结果刷新即丢。** 草稿执行不写库，结果只存在一次 HTTP 响应里。§4 用单表 JSON 快照解决。

## 2. 核心原则

> **调试可以看，但不能被当成「结论」。**

用例的通过态、报告中心、看板通过率、计划批次、CI 门禁、通知规则，全部只认 `tb_execution`。
调试结果只写入 `tb_debug_run`，仅供人工回看，**不参与任何判定**。

## 3. 草稿执行：`POST /api/execute/draft`

请求体 `CaseDraftExecuteRequest`：

| 字段 | 说明 |
|---|---|
| `envId` | 必填，目标环境 |
| `steps` | 必填，前端当前编辑态步骤（最多 200 条），结构与 `StepDTO` 一致 |
| `caseId` | 可空。仅用于读取参数化数据集；为空即单轮执行 |
| `caseName` | 可空，用例名快照（草稿态取表单值） |
| `persist` | 可空，默认 `true`；传 `false` 则完全不留痕 |

与正式执行的关系（**必须走同一套语义**）：

```
executeCase(caseId, req)          executeDraft(req)
      │                                 │
      ├── 从库读 CaseStepVO              ├── toDraftSteps(前端 DTO)  ← 唯一差异
      │                                 │      （按 pre→main→post + sortOrder 排序，id 留空）
      ├── loadDatasetRows(caseId)       ├── caseId 非空才读数据集
      └────────► runRounds(...) ◄───────┘
                     │
              ┌──────┴───────┐
       persistExecution()   debugRunService.save()
         → tb_execution       → tb_debug_run
         → 报告/看板/通知        （只留痕）
```

`runRounds` 是抽出来的执行主体（多轮循环 + 每轮 `expandSteps` 展开 + 逐步骤执行 + 统计），
两条链路共用。抽方法而不是复制，是为了避免「调试通过、正式执行失败」这类无法复现的分歧。

## 4. 调试留痕：`tb_debug_run`

单表 + 两份 JSON 快照，不拆明细子表：

| 列 | 说明 |
|---|---|
| `project_id` | 归属校验依据（拦截器要用） |
| `case_id` | 未保存草稿为 NULL |
| `case_name` / `env_name` | 名称快照，避免用例改名后看不懂历史 |
| `status` / `total_rounds` / `total_steps` / `passed_steps` / `failed_steps` / `duration_ms` | 列表页展示用，避免拉 JSON |
| `draft_hash` | 步骤定义 SHA-256，用于判断两次调试是否为同一版草稿 |
| `draft_json` | 当时执行的步骤定义快照 |
| `result_json` | `CaseExecuteVO` 快照，**响应体/请求头等已截断** |

为什么不复用 `tb_execution` 三表：调试是高频、短生命周期数据，需要的是「回看这一次」，
不是「SQL 级统计」；拆三表会让查询、清理、报表都要维护两套，收益为零。

### 体积控制

`BodyTruncator`：头 4096 + 尾 2048 字符，中间标注 `[已截断 N 字符]`。
截断只作用于**落库的快照**（深拷贝后处理），返回给前端的执行结果仍是完整报文。

### 生命周期

- 保留 14 天；每个用例保留最近 10 条（`purgeExtraPerCase` 用窗口函数一次完成）。
- 清理为**物理删除**（流水数据，逻辑删除会让表无限膨胀），每日 03:20 由 `@Scheduled` 触发。
- `case_id` 为 NULL 的草稿记录不参与「每用例保留 N 条」，交给时间兜底。

## 5. 隔离边界（四条硬约束）

1. **表边界**：调试只写 `tb_debug_run`。`DebugRunService` 不注入 `ExecutionMapper`，
   反之报告中心/看板/计划批次/CI/通知也不得注入 `DebugRunMapper`。
2. **接口边界**：`/api/execute/draft`、`/api/execute/debug/**` 独立前缀；
   正式执行仍是 `/api/execute/case/{id}`、`/api/execute/{executionId}`、`/api/execute/list`。
3. **ID 边界**：`debugRunId` 与 `executionId` 是两套命名空间。
   **禁止把 `debugRunId` 传给任何接受 `executionId` 的入参或路由**——同号不同记录，
   页面会静默打开另一条无关报告，比 404 更难排查。
4. **语义边界**：调试结果不参与用例通过态、不进 `tb_notify`、不进 CI 判定。

### 归属校验必须登记（安全项，非体验项）

`ProjectAccessInterceptor.OWNERSHIP_TABLES` 中：

```java
Map.entry("/api/execute/debug/", "tb_debug_run"),   // 必须放在 "/api/execute/" 之前
```

若漏登记，`/api/execute/debug/run/{id}` 会命中 `/api/execute/` → `tb_execution`：
查不到就放行（等于可越权读他项目的调试快照），撞上同号 execution 则误报 403。
映射表按前缀长度取最长匹配，所以放在 `/api/execute/` 之前是语义要求，不是顺序依赖。

## 6. 接口清单

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/execute/draft` | 草稿试运行（写 `tb_debug_run`，不写 `tb_execution`） |
| GET | `/api/execute/debug/runs?caseId=&page=&size=` | 调试记录分页（只返回摘要列） |
| GET | `/api/execute/debug/run/{debugRunId}` | 调试记录详情（步骤快照 + 结果快照） |

权限沿用拦截器矩阵：读任意项目成员（含 VIEWER）；写需 DEVELOPER。

## 7. 验收（隔离成立的证据）

本地实测（env 3 / project 3）：

| 场景 | 预期 | 实测 |
|---|---|---|
| 草稿执行成功 | `tb_execution` 行数不变 | 132 → 132，`tb_debug_run` 0 → 1 |
| 失败断言 | 仅 `tb_debug_run` +1 | 1 → 2，`tb_execution` 仍 132 |
| `persist=false` | 不落任何库 | 行数不变 |
| 报告中心 `/list` | 总数不受调试影响 | total=132（与执行表一致） |
| VIEWER 调草稿执行 | 403 | 403「至少需要 DEVELOPER」 |
| 跨项目读调试详情 | 403 | 403「该资源不属于当前项目」 |

回归用 SQL：

```sql
SELECT (SELECT COUNT(*) FROM tb_execution)  AS exec_cnt,
       (SELECT COUNT(*) FROM tb_debug_run)  AS debug_cnt;
-- 调试前后 exec_cnt 必须完全一致
```

## 8. 明确不做的

- **不复用执行报告 UI 的路由**：调试结果在编辑页抽屉内渲染，不跳 `/execution/:id`。
- **不做调试数据统计**：跨调试的失败率分析无人消费，且一旦开始做就会诱导把调试数据并入看板。
- **不做草稿单步重试**：草稿分钟级就变，重试没有意义。
