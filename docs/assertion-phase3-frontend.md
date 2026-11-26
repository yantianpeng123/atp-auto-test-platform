# 断言引擎扩展 · 阶段三设计方案：前端编辑器抽取与展示统一

> 状态：方案待评审
> 上游文档：`docs/assertion-engine-redesign.md`（第 7 节）、`docs/assertion-phase2-json-schema.md`
> 交付形态：纯前端，依赖阶段一/二的后端能力
> 关联代码：`views/case/edit.vue`、`views/base/component/edit.vue`、`views/execute/report.vue`、`views/case/index.vue`、`api/types.ts`

## 1. 先更正一处事实

主方案第 7.1 节写的是「`case/edit.vue` 与 `base/component/edit.vue` 目前各有一份完全重复的断言编辑逻辑」。逐行核实后，**这个描述不准确**：

| 页面 | 断言编辑 UI | 断言读写函数 | 断言相关 CSS |
|---|---|---|---|
| `views/case/edit.vue` | ✅ 有，模板 265–315 行 | ✅ `serializeAssertions` / `parseAssertions` | ✅ 使用中 |
| `views/base/component/edit.vue` | ❌ **没有** | ✅ `serializeAssertions` / `parseAssertions`（997、1002 行） | ❌ 1397–1425 行是复制过来的死样式 |

也就是说组合组件页**能读能存，但界面上根本改不了断言**。`ApiComponentStep` 实体里有 `assertions` 字段、后端也会执行它，但用户在页面上无法新增一条。

这带来两个后果，本阶段必须正面处理：

1. 抽取组件的收益不是「消除两份重复 UI」，而是「新建一份 UI，两个页面共用」；
2. 组合组件页要么补上编辑入口，要么把这条链路（字段 + 读写函数 + 死样式）整体删掉，不能继续挂着半截。

## 2. 现状盘点

### 2.1 断言结果有 4 个展示点

| 位置 | 形态 | 列 |
|---|---|---|
| `views/execute/report.vue` 161–177 | `el-table` | 类型 / 路径 / 运算符 / 期望 / 实际 / 结果 / 说明 |
| `views/case/index.vue` 301–325 | 原生 `table` | 类型 / 路径 / 操作符 / 期望 / 实际 / 结果（无说明） |
| `views/case/edit.vue` 585–590 | 折叠项 | 标签 + message，只有一行 |
| `views/base/component/edit.vue` 438 | 折叠项 | 同上 |

新增 `label`、中文类型名、`<空>` 占位、长文本折叠这几件事，如果四处各改一遍，必然出现「报告页显示中文、调试抽屉还是英文」的不一致。所以本阶段除了编辑器，还要抽一个**结果展示组件**。

### 2.2 类型定义

`api/types.ts` 里的 `AssertionItem` 只有 4 个字段（`type` / `path` / `operator` / `expected`），`type` 已预留 `'time'`，但 `operator` 只有 `eq` / `notEq` / `contains` / `exists` 四个。

### 2.3 编辑器现状（`case/edit.vue`）

- 默认折叠，点「断言」按钮才展开（`showAssertions`）；
- 类型只有 4 个选项：状态码 / JSONPath / 响应头 / 响应体包含；
- 操作符下拉**只在 jsonPath / header 下才出现**，`status` 和 `body` 根本没有操作符概念；
- 期望值显隐靠 `showExpected(a)`，占位文案靠 `assertionExpectedPlaceholder(a)`，两个函数各自硬编码 type；
- 新增断言的默认值是 `{ type: 'status' }`，操作符为空（后端按 `eq` 兜底）。

这套结构在 4 种类型、4 个操作符时能撑住；扩到 6 种类型、17 个操作符、外加 `transform` / `saveAs` / `valueType` 之后，单行放不下，必须改版面。

## 3. 目标与范围

**做**：

- 新建 `components/AssertionEditor.vue`，作为唯一的断言编辑入口
- 新建 `components/AssertionResultTable.vue`，统一四处结果展示
- `case/edit.vue` 接入编辑器，删掉 4 个硬编码函数
- `component/edit.vue` 补上编辑器（或按决策删除整条链路，见 6.2）
- 扩展 `AssertionItem` 类型与中文元数据表
- `parseAssertions` / `serializeAssertions` 收到 `utils/assertion.ts`，供两个页面共用

**不做**：

- 断言的拖拽排序、复制单条、批量导入导出
- Schema 的可视化表单（只给文本域 + 格式化）
- 断言的模板/片段复用
- 移动端适配（平台本来就是桌面端）

## 4. 版面设计

字段从 3 个涨到最多 8 个，单行排不下，改成**主行 + 高级行**两段式：

```
┌ 主行 ───────────────────────────────────────────────────────────┐
│ [类型 ▾] [路径/请求头名 ______] [操作符 ▾] [期望值 ____] [启用] [删除] │
└─────────────────────────────────────────────────────────────────┘
  高级 ⌄
┌ 高级行（默认折叠，单个断言展开）────────────────────────────────┐
│ [加工 ▾] [找哪个子串 ___] [值类型 ▾] [通过后存为变量 ______]      │
└─────────────────────────────────────────────────────────────────┘
```

设计上的三个取舍：

1. **高级项默认折叠**。日常 80% 的断言只用到「类型 + 路径 + 操作符 + 期望值」，把 `transform` / `valueType` / `saveAs` 摊在主行会让表单变得吓人。
2. **不加第三条输入框**。`between` 需要两个值，用「期望值 ~ 上限」两个输入框并排，中间一个「~」分隔符，不做成独立行。
3. **`schema` 类型的期望值直接换成 6 行文本域**，而不是弹窗编辑。弹窗会打断配置节奏，文本域加一个「格式化」按钮就够。

## 5. 元数据驱动（关键设计）

现在的实现是 `switch (a.type)` 硬编码，每加一个类型要改 3 处（模板、`showExpected`、placeholder）。改造后把这些收敛到一张常量表：

### 5.1 类型表 `TYPE_META`

| 键 | 中文名 | 需要路径 | 路径占位 | 可用操作符 |
|---|---|---|---|---|
| `status` | 状态码 | 否 | — | eq / notEq / gt / gte / lt / lte / between / in / notIn |
| `jsonPath` | 响应字段 | 是 | `$.code` | 全部 17 个 |
| `header` | 响应头 | 是 | `Content-Type` | eq / notEq / contains / notContains / exists / regex / in |
| `body` | 响应体文本 | 否 | — | contains / notContains / regex / exists / length |
| `time` | 响应耗时(ms) | 否 | — | eq / gt / gte / lt / lte / between |
| `schema` | 结构校验 | 可选 | `$.data`（可留空） | 固定 `valid` |

### 5.2 操作符表 `OPERATOR_META`

每个操作符声明三件事：中文名、是否需要期望值、是否需要第二个期望值。

| 分组 | 操作符 | 中文名 | 需要期望值 |
|---|---|---|---|
| 相等 | eq / notEq | 等于 / 不等于 | 是 |
| 包含 | contains / notContains | 包含 / 不包含 | 是 |
| 存在 | exists / notExists / notBlank / isNull / isNotNull | 存在 / 不存在 / 非空白 / 为空 / 不为空 | 否 |
| 数值 | gt / gte / lt / lte | 大于 / 大于等于 / 小于 / 小于等于 | 是 |
| 区间 | between | 介于 | 是（两个） |
| 文本 | regex | 匹配正则 | 是 |
| 枚举 | in / notIn | 属于 / 不属于 | 是（逗号分隔） |
| 结构 | valid | 符合 Schema | 否 |

这张表同时被三处消费：编辑器的下拉与联动、保存前的合法性校验、结果表格的中文映射。**只维护一份**。

## 6. 交互规则

### 6.1 切换不销毁数据，序列化时按类型过滤

用户把类型从 `jsonPath` 切到 `status` 再切回来，路径不该丢。所以：

- 切类型：**不清空**已填字段，只隐藏不适用的控件，并把操作符切到该类型的第一个合法值；
- 保存时：按类型的字段白名单序列化，`status` 的 JSON 里不会出现 `path`，`schema` 的 JSON 里不会出现 `operator`。

这样既避免误删用户输入，也保证落库的 JSON 干净、可读。

### 6.2 组合组件页的两种选择（需要拍板）

| 方案 | 做法 | 代价 |
|---|---|---|
| **A（推荐）** | 接入 `<AssertionEditor>`，让组件步骤能配断言 | 多一个页面的回归范围；但补齐了「后端会执行、界面配不了」的缺口 |
| B | 删除 `assertions` 字段、读写函数、死样式，组件步骤断言一律继承接口定义 | 改动小，但等于承认这条能力不存在；若将来要用还得重做 |

倾向 A：后端 `tb_api_component_step.assertions` 已经参与执行，B 方案会让数据模型和实际能力长期对不上。

### 6.3 期望值输入框的联动

| 场景 | 表现 |
|---|---|
| 操作符为 `exists` / `isNull` 等无需期望值 | 隐藏输入框，但**保留已填的值**（切回来还在），序列化时按操作符决定是否写入 |
| `between` | 两个输入框，用 `~` 连接，两个都必填 |
| `transform=length` | 占位文案改成「期望长度，填整数」 |
| `type=schema` | 换成 6 行文本域 + 右上角「格式化」按钮 + 右下角字符数（超过 64K 标红） |
| 任意 | 右侧灰字提示「支持 ${变量}」 |

### 6.4 `saveAs` 的校验

- 失焦即校验：`^[A-Za-z_][A-Za-z0-9_]*$`，不合法当场红框提示，不等到保存；
- 与已有变量名重复时不报错（运行期后者覆盖前者，属正常用法），但给一行浅色提示；
- 占位文案：「通过后写入变量名，如 itemCount」。

### 6.5 启用开关

- 关闭时整行 `opacity: 0.5`，控件仍可编辑（用户可能只是临时停用，还要调参数）；
- 保存时**保留在 JSON 里**并置 `enabled: false`，后端跳过执行。不能从数组里删掉，否则用户重新打开开关时配置已经没了。

### 6.6 空状态

没有断言时显示一行灰字「还没有断言，添加一条来判断响应是否符合预期」+ 添加按钮，而不是空白区域。

## 7. 组件接口

`components/AssertionEditor.vue`

| 项 | 内容 |
|---|---|
| `props.modelValue` | `AssertionItem[]` |
| `props.disabled` | 可选，报告页/只读场景用 |
| `emits` | `update:modelValue` |
| 内部状态 | **不持有副本**，所有编辑直接作用于传入数组的元素，避免父子两份数据不同步（这是断言回显错乱的常见来源） |
| 依赖 | 只依赖 `api/types.ts` 的类型和 `utils/assertion.ts` 的元数据表 |

`components/AssertionResultTable.vue`

| 项 | 内容 |
|---|---|
| `props.rows` | `AssertionResultVO[]` |
| `props.compact` | 调试抽屉用紧凑模式（隐藏说明列） |
| 展示 | 结果标签 / 断言名（`label` 优先，其次「中文类型 + 路径」）/ 期望 / 实际 / 说明 |
| 空值 | `null` 显示 `<空>`，不显示字符串 `null` |
| 长文本 | 超过 3 行截断，点击展开；提供复制按钮 |

## 8. 两个编辑页的接入

### 8.1 `case/edit.vue`

1. 用 `<AssertionEditor v-model="activeStep.assertions" />` 替换 265–315 行整块；
2. 保留外层「断言」按钮与折叠逻辑（`toggleAssertions` / `showAssertions`）；
3. 删除 `showExpected`、`assertionExpectedPlaceholder`、`addAssertion`、`removeAssertion` 四个函数（后两个移入组件）；
4. `parseAssertions` / `serializeAssertions` 移到 `utils/assertion.ts`，两处 import 改为引用工具函数；
5. 保存前的步骤校验里，若某条断言缺必填项（如 `jsonPath` 没填路径），给出「第 N 条断言缺少路径」的提示，而不是静默丢弃。

### 8.2 `component/edit.vue`

按 6.2 的决策：

- 选 A：同样接入 `<AssertionEditor>`，挂在步骤详情区（与 `case/edit.vue` 的层级一致），并删除 1397–1425 行的死样式；
- 选 B：删除 `assertions` 字段、`serializeAssertions` / `parseAssertions`、死样式，以及保存/回显时对该字段的读写。

### 8.3 结果展示的四处替换

| 文件 | 改法 |
|---|---|
| `views/execute/report.vue` | 表格替换为 `<AssertionResultTable :rows="step.assertResults" />` |
| `views/case/index.vue` | 同上，`compact` 模式 |
| `views/case/edit.vue` 调试抽屉 | 同上，`compact` 模式 |
| `views/base/component/edit.vue` 调试抽屉 | 同上，`compact` 模式 |

建议分两次提交：第一次只抽组件、保持 DOM 结构完全一致（纯重构，便于回归）；第二次再统一视觉与列定义（可感知变更）。

## 9. 类型定义变更

`api/types.ts`：

```ts
export type AssertionType = 'status' | 'jsonPath' | 'header' | 'body' | 'time' | 'schema'
export type AssertionTransform = 'none' | 'length' | 'index' | 'first'
export type AssertionOperator =
  | 'eq' | 'notEq' | 'contains' | 'notContains' | 'exists' | 'notExists' | 'notBlank'
  | 'gt' | 'gte' | 'lt' | 'lte' | 'between' | 'regex'
  | 'in' | 'notIn' | 'isNull' | 'isNotNull' | 'valid'

export interface AssertionItem {
  type: AssertionType
  path?: string
  transform?: AssertionTransform
  transformArg?: string
  operator?: AssertionOperator
  expected?: string
  expected2?: string
  valueType?: 'auto' | 'number' | 'string' | 'boolean' | 'json'
  schema?: string
  saveAs?: string
  label?: string
  enabled?: boolean
}
```

所有新增字段都是可选的，老用例回显不需要转换。

## 10. 兼容与回归清单

| 场景 | 期望 | 验证方式 |
|---|---|---|
| 打开存量用例 | 4 种老断言正常回显，`operator` 缺省按 `eq` 显示 | 手工打开 3 条含老断言的用例 |
| 保存存量用例 | `assertions` JSON 与改造前逐字段一致，不多出空字段 | 保存前后对比数据库字段 |
| 组合组件保存 | `assertions` 不被清空（当前 parse→serialize 往返不能破坏） | 打开组件 → 改个名称 → 保存 → 查库 |
| 调试运行 | 断言结果正常展示，`label` 为空时不报错 | 跑一条带断言的用例 |
| 报告页 | 历史数据（`label` 为 `NULL`）显示为「中文类型 + 路径」 | 打开旧报告 |
| 精确重试 | 重试后生成的报告断言展示一致 | 重跑失败步骤 |
| 类型切换 | 切走再切回，已填内容不丢 | 手工操作 |
| 空断言保存 | 序列化为 `undefined`，不写空数组 | 保存后查库 |

## 11. 工作量与顺序

| 顺序 | 内容 | 预估 |
|---|---|---|
| 1 | `utils/assertion.ts`：类型/操作符元数据表 + parse/serialize | 0.3 天 |
| 2 | `AssertionEditor.vue`（主行 + 高级行 + 联动） | 0.5 天 |
| 3 | `case/edit.vue` 接入 + 删旧函数 + 回归 | 0.2 天 |
| 4 | `AssertionResultTable.vue` + 四处替换 | 0.3 天 |
| 5 | `component/edit.vue`（按 6.2 决策） | 0.2 天 |

合计约 1.5 天。校验方式沿用项目惯例：`vue-tsc --noEmit` 必须 0 错误，`vite build` 通过。

## 12. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 表单变复杂，老用户不适应 | 配置效率下降 | 高级项默认折叠；主行保持 5 个控件以内 |
| 组件抽取引发回显错乱 | 保存后断言丢失，属严重问题 | 组件不持有副本，直接改传入数组；先做纯重构提交，再改样式 |
| 四处结果展示改造面大 | 回归成本高 | 抽表组件，分两次提交 |
| `enabled=false` 被误当作删除 | 用户重新启用时配置丢失 | 明确：关闭只置标志，不从数组移除 |
| 组合组件补 UI 超出预期范围 | 影响交付时间 | 作为独立决策项（6.2），可延后但需先定方向 |
