# 断言引擎扩展 · 阶段二设计方案：JSON Schema 校验与落库调整

> 状态：方案待评审
> 上游文档：`docs/assertion-engine-redesign.md`（第 5.3、6 节）
> 交付形态：仅后端 + 数据库，前端 UI 在阶段三
> 关联代码：`AssertionEngine`、`ExecuteServiceImpl`、`ExecutionAssertion`、`AssertionResultVO`

## 1. 这个阶段解决什么问题

阶段一之后，断言能判断「值等于多少、大于多少、匹配什么正则」，但判断不了**结构**：接口把 `data.items` 从数组改成对象、把 `id` 从数字改成字符串、把必填字段删掉，只要断言里没有逐字段写规则，测试就照样通过。

这类问题在联调和上游改版时最常见，也是最典型的「契约漂移漏测」。本阶段引入 JSON Schema 校验，用一份结构描述覆盖整个响应对象，同时把落库字段加宽，避免长文本被截断。

**做**：

- 支持 `type = schema` 的断言，直接对响应体做 Draft 7 校验
- `tb_execution_assertion` 的 `expected` / `actual` / `message` 加宽为 `TEXT`，新增 `label` 列
- 实体与 VO 补 `label` 字段，落库与查询链路透传

**不做**：

- Schema 的在线可视化编辑（阶段三给文本域 + 格式化按钮）
- 远程 `$ref` 拉取（只允许同文件内部引用，避免引入网络依赖）
- OpenAPI 自动生成 Schema（属 OpenAPI 导入需求，另开）

## 2. 现状核实

写方案前逐项确认了代码实况，以下都是事实而非推测：

| 位置 | 现状 | 对本阶段的影响 |
|---|---|---|
| `tb_execution_assertion` | `expected` / `actual` / `message` 均为 `VARCHAR(500)`，无 `label` 列 | 需迁移脚本；Schema 文本与校验错误放不下 |
| `ExecutionAssertion` 实体 | 9 个业务字段，无 `label` | 需加字段并在落库处赋值 |
| `AssertionResultVO` | `type` / `path` / `operator` / `expected` / `actual` / `passed` / `message` | 需加 `label`；`schema` 复用 `expected` 承载 Schema 文本还是单独字段，见 6.3 |
| `AssertionEngine.evaluate` | 签名 `(Map, int statusCode, Map headers, String respBody)`，`switch` 只有 4 个分支 | 需加 `schema` 分支并委托给新类 |
| `runAssertions` | `ExecuteServiceImpl` 私有方法，逐条调 `evaluate` | 阶段一的 `saveAs`/`durationMs` 也在这里改，注意合并冲突 |
| 落库处 | `ExecuteServiceImpl` 第 944–959 行，逐字段 `set` 后 `insert` | 需补 `label` |
| `pom.xml` | Java 17、Spring Boot 3.2.5、无任何 JSON Schema 依赖 | 需新增依赖，见第 4 节 |
| 迁移脚本 | 已有 `migration_v3` / `v4` / `v5` | 新脚本命名为 `migration_v6_assertion_extend.sql` |

## 3. 设计目标

1. 用户在断言里粘一份 Schema，执行时能判断响应体是否符合，失败时给出**能定位到字段**的原因。
2. 不改变现有断言的执行结果，存量数据零迁移。
3. Schema 校验的引入不能让执行变慢或变脆（单步耗时增加控制在 1ms 内，Schema 编译结果必须复用）。
4. 依赖可替换：把第三方库关在一个类后面，将来换实现只改一处。

## 4. 依赖选型（本阶段最大的风险点）

### 4.1 候选

| 库 | 优点 | 问题 |
|---|---|---|
| `com.networknt:json-schema-validator` | 支持 Draft 4/6/7/2019-09/2020-12，基于 Jackson，社区活跃 | 传递依赖 Jackson，存在版本冲突风险（见下） |
| `everit-org/json-schema` | 历史悠久 | 已停止维护，不支持新 Draft |
| 自己实现最小校验 | 无依赖 | 只够做 `type`/`required`，`$ref`/`oneOf`/`patternProperties` 全要重写，不划算 |

选 `networknt`，但必须处理好版本。

### 4.2 版本冲突的具体风险

`networknt` 1.5.x 的 POM 把 `jackson-databind` 的编译版本固定在 **2.18.3**；而 Spring Boot 3.2.5 的 BOM 会把 Jackson 统一锁到 **2.15.4**。直接引入 1.5.x 会出现两种情况：

- 不加干预：项目里同时存在两个 Jackson 版本，运行期行为不可预期；
- 被 BOM 压回 2.15.4：编译通过的代码在运行期调用了 2.18 才有的 API，抛 `NoSuchMethodError`。

**结论：优先选 `1.0.87`（1.0.x 最终版）**，它面向 Jackson 2.13/2.14 编译，在 2.15 上运行兼容性最好，且 Draft 7 支持完整。落地时按以下步骤验证，任一步不通过就退回到「隔离 Jackson 版本」方案：

1. `mvn dependency:tree -Dincludes=com.fasterxml.jackson.core` 确认只有 2.15.4；
2. 用一个含 `$ref`、`oneOf`、`format: date-time` 的 Schema 跑单测；
3. 起服务跑一条真实用例，确认无 `NoSuchMethodError` / `NoClassDefFoundError`。

### 4.3 依赖引入时要排除的东西

`networknt` 会带进 `jackson-dataformat-yaml` 和 `com.ethlo.time:itu`。我们只用 JSON，不用 YAML，前者可以排除；`itu` 负责 `date-time` 的严格校验，保留（体积很小）。

### 4.4 离线与构建影响

- 本地仓库当前是离线模式（`mvn -o`），新增依赖必须先联网 `mvn dependency:get` 拉一次，否则后续离线构建会失败。
- 阿里云服务器上的后端镜像是 `mvn package` 后打进镜像的，重新构建时需要能访问 Maven 中央仓库或公司私服。若内网不通，需要提前把 jar 放进私服，否则镜像构建会卡在下载依赖。

## 5. 执行语义设计

### 5.1 触发方式

```json
{ "type": "schema", "schema": "{\"type\":\"object\",\"required\":[\"code\"]}", "label": "响应结构符合契约" }
```

- `type = schema` 时**忽略 `operator`**，配置了就执行校验；`passed` 完全由校验结果决定。
- `path` 可选：不填校验整个响应体；填了则只校验该 JSONPath 取到的子节点（用于只关心 `$.data` 的场景）。
- `enabled = false` 时照常跳过，不产生结果行。

### 5.2 Draft 版本策略

- 固定使用 `SpecVersion.VersionFlag.V7` 的工厂。
- Schema 自身写了 `$schema` 且不是 Draft 7 时：**不报错，仍按 Draft 7 解释**，但在 `message` 里追加一句「Schema 声明为 XXX，本平台按 Draft 7 校验」，避免用户以为校验了什么却没生效。
- 不支持远程 `$ref`：遇到 `http(s)://` 开头的 `$ref` 直接判失败，提示「不支持远程引用」。同文档内 `#/definitions/...` 正常支持。

### 5.3 校验对象

- 响应体为空或不是合法 JSON → 断言失败，`message` 写「响应体不是合法 JSON，无法做结构校验」，不做「空对象」兜底。
- `path` 有值但取不到节点 → 失败，`message` 写「路径 `$.data` 未取到节点」。
- 响应体超过 5MB → 失败并提示，避免超大报文把执行线程拖住（这个上限写进常量，后续可调）。

### 5.4 结果映射

| 字段 | 取值 |
|---|---|
| `type` | `schema` |
| `path` | 用户填的 JSONPath，未填为空 |
| `operator` | 固定 `valid` |
| `expected` | Schema 文本（阶段二先这样存，加宽为 TEXT 后无长度问题） |
| `actual` | **摘要，不是整段响应**：通过时存 `OK`；失败时存第一条错误的 `instanceLocation`，如 `/data/price` |
| `passed` | 校验结果 |
| `message` | 见 5.5 |

`actual` 存摘要而不是整个 body，是为了让报告页表格保持可读——把 200KB 的响应塞进单元格，前端只会显示一串省略号。

### 5.5 错误消息格式

失败时取前 3 条错误，拼成一行，末尾带总数：

```
/data/price: must be greater than 0; /data/items/0/id: must be string（共 5 处不符合）
```

只取 3 条是因为报告单元格放不下，且绝大多数情况下第一条就能定位问题；完整错误不落库，避免为了一次失败写入几 KB 文本。

### 5.6 缓存与性能

- Schema 编译是重操作（毫秒级），必须缓存。缓存键用 Schema 文本的 SHA-256，值用编译后的 `JsonSchema` 对象。
- 缓存容量 200，超出按 LRU 淘汰（`LinkedHashMap` 加访问序即可，不引 Caffeine 这类新依赖）。
- `JsonSchema` 本身不可变、线程安全，可跨线程复用；缓存容器需要加锁或用 `ConcurrentHashMap` + 手动淘汰。
- 校验本身对 100KB 以内的报文通常在 1ms 量级，对执行耗时影响可忽略。

### 5.7 限额

| 项 | 上限 | 超限行为 |
|---|---|---|
| Schema 文本 | 64KB | 保存时就拒绝（前端 + 后端双重校验） |
| 响应体 | 5MB | 执行时判失败并提示 |
| 单次校验返回错误数 | 展示 3 条 | 其余只计数 |

## 6. 数据结构与落库

### 6.1 迁移脚本 `db/migration_v6_assertion_extend.sql`

三件事：

1. `expected` / `actual` / `message` 从 `VARCHAR(500)` 改为 `TEXT`（`message` 也要改，Schema 错误串可能超 500）；
2. 新增 `label VARCHAR(200) DEFAULT NULL COMMENT '断言别名' AFTER path`；
3. 不改索引、不改主键，避免大表重建时的额外风险。

`type` / `operator` 的 `VARCHAR(20)` 不用动：`jsonPath`、`notContains`、`isNotNull` 都在 20 字符内。

### 6.2 `schema.sql` 同步

新部署的库直接走 `schema.sql` 初始化，不会执行 migration 脚本，所以**建表语句必须同步修改**，两处保持一致。服务器上已有的库执行一次迁移脚本即可。

> 注意：之前踩过「初始化脚本字符集」的坑，本次脚本里不含中文数据，只有中文注释，不受影响；但执行时仍建议带 `--default-character-set=utf8mb4`。

### 6.3 实体与 VO

| 文件 | 改动 |
|---|---|
| `ExecutionAssertion` | 加 `private String label;`，位置在 `path` 之后，与列顺序一致 |
| `AssertionResultVO` | 加 `private String label;`，由引擎从断言 JSON 透传 |
| `ExecuteServiceImpl` 落库处 | 补 `ea.setLabel(a.getLabel())` |

Schema 文本放在 `expected` 里而不是新开列：断言规则本身是 JSON 存的（`tb_case_step.assertions`），结果表只是快照，没必要为 Schema 多加一列。

## 7. 后端改造点

按文件说明「改什么」，不写实现：

| 文件 | 改动内容 |
|---|---|
| `AssertionEngine` | `switch` 加 `case "schema"` 分支，判空后委托给新类；主流程保持 150 行内 |
| 新增 `core/SchemaValidator` | 唯一接触第三方库的类：Schema 编译 + 缓存 + 校验 + 错误消息拼装。对外只暴露 `validate(schemaText, body, path)` 返回 `(passed, actual, message)` |
| `AssertionResultVO` | 加 `label` |
| `ExecutionAssertion` | 加 `label` |
| `ExecuteServiceImpl` | 落库补 `label`；`runAssertions` 里 `label` 无需替换变量（它是展示文案，不参与比较） |
| `pom.xml` | 加 `json-schema-validator`，排除 `jackson-dataformat-yaml` |
| `db/migration_v6_assertion_extend.sql` | 新建 |
| `db/schema.sql` | 同步建表语句与注释 |

`SchemaValidator` 单独成类而不是塞进 `AssertionEngine`，是因为它是唯一引入外部库的地方：将来要换实现或去掉依赖，只动这一个文件。

## 8. 前端的最小配合（非本阶段交付）

本阶段结束时，功能可以通过两种方式验证，不需要 UI：

1. 用接口导入/手工写入 `tb_case_step.assertions`，跑用例看结果；
2. 在 H2/MySQL 里直接查 `tb_execution_assertion`。

完整的 Schema 文本域、格式化按钮、`label` 展示都在阶段三。但有一处例外建议提前做：**报告页的 `label` 列**。否则阶段二上线后用户看到一条 `type=schema` 的断言，既不知道它校验了什么，也看不出错在哪。

## 9. 测试方案

| 层次 | 用例 |
|---|---|
| 单元 | 合法 Schema 通过；缺必填字段失败；类型不符（`id` 数字被声明为 string）失败；`$ref` 内部引用正确解析；非法 Schema 文本给出「Schema 本身不合法」而非 500 |
| 单元 | 空响应体、非 JSON 响应体、超过 5MB 响应体、`path` 取不到节点 |
| 单元 | 同一 Schema 连续校验 100 次，确认编译只发生一次（可用计数器断言） |
| 集成 | 真实 MySQL + 一条含 `schema` 断言的用例，核对 `tb_execution_assertion` 的 `expected` 未被截断、`label` 正确落库 |
| 回归 | 存量 4 种类型断言结果与改造前完全一致（尤其 `body` + `contains`） |
| 兼容 | 老库执行迁移脚本后，历史数据可正常查询，`label` 为 `NULL` 时前端不报错 |

## 10. 验收标准

- [ ] `type=schema` 能对整包和指定 `path` 两种模式校验
- [ ] 失败消息能定位到具体字段，且不超过 3 条 + 总数
- [ ] 迁移脚本在存量库上可重复执行不报错（用 `IF NOT EXISTS` 判断列）
- [ ] 新库用 `schema.sql` 初始化后无需再跑迁移
- [ ] 存量断言执行结果零变化
- [ ] 单步执行耗时增加 < 2ms（100KB 报文基准）

## 11. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| Jackson 版本冲突 | 运行期 `NoSuchMethodError`，且难定位 | 优先 1.0.87；用 `dependency:tree` 与真实用例双重验证 |
| 构建环境无外网 | 镜像构建失败 | 提前把依赖推私服，或本地 `mvn -o` 预下载后挂载仓库 |
| Schema 写错导致误判 | 用户以为是接口问题 | Schema 本身不合法时明确区分「Schema 错误」与「响应不符合 Schema」 |
| 缓存无界 | 大量不同 Schema 撑爆内存 | 容量 200 + LRU |
| 迁移脚本在大表上锁表 | 执行期间写入阻塞 | 只改列类型与加列，`tb_execution_assertion` 当前数据量小，风险低；生产执行前备份 |

## 12. 工作量与顺序

| 顺序 | 内容 | 预估 |
|---|---|---|
| 1 | 迁移脚本 + `schema.sql` 同步 + 实体/VO/落库补 `label` | 0.5 天 |
| 2 | 引依赖 + `SchemaValidator`（含缓存、限额、消息拼装） | 0.5 天 |
| 3 | `AssertionEngine` 接分支 + 单元测试 | 0.5 天 |
| 4 | 集成验证（真实库）+ 回归 | 0.5 天 |

合计约 2 天，其中约半天花在依赖与构建环境的验证上——这部分不可省，它决定了方案能不能落地。
