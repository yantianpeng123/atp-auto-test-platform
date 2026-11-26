# 断言引擎扩展设计

> 状态：方案待评审（2026-11-25 已按外部方案对比调整，见附录 A）
> 适用版本：v1.0.x
> 关联代码：`com.atp.module.execute.core.AssertionEngine`、`ExecuteServiceImpl#executeStep`

## 1. 背景

当前断言只有 4 种类型（`status` / `jsonPath` / `header` / `body`）和 4 个操作符（`eq` / `notEq` / `contains` / `exists`），实际使用中暴露三个硬伤：

1. **测不了数值关系**。响应时间、金额、库存、分页总数这些"必须大于/小于某值"的校验做不了，只能退化成一个固定值 `eq`，业务一变就误报。
2. **测不了结构**。接口返回字段增删、类型变化（`id` 从数字变字符串）完全检测不到，属于典型的"契约漂移漏测"。
3. **期望值不能引用变量**。同一套断言复制到不同数据集/环境时要手改，参数化用例的价值被砍掉一半。

前端 `AssertionItem` 类型里其实**已经预留了 `time`（响应耗时）类型**，placeholder 都写好了，但后端 `AssertionEngine` 没有对应分支，属于半成品。

## 2. 现状

### 2.1 数据链路

```
tb_case_step.assertions (JSON 列)
  └─ CaseStepVO.assertions (String，原样透传)
       └─ ExecuteServiceImpl#runAssertions(assertionsJson, statusCode, headers, body)
            └─ AssertionEngine#evaluate(assertion, statusCode, headers, body)
                 └─ AssertionResultVO { type, path, operator, expected, actual, passed, message }
                      └─ tb_execution_assertion（每条断言一行）
```

### 2.2 当前结构

```json
{ "type": "jsonPath", "path": "$.code", "operator": "eq", "expected": "200" }
```

### 2.3 关键限制

| 位置 | 限制 | 影响 |
|---|---|---|
| `AssertionEngine.evaluate` | 入参没有 `durationMs` | 耗时断言无法实现 |
| `readJsonPath` | 返回 `String`，类型信息丢失 | 无法区分数字/字符串/布尔 |
| `compare` | 纯字符串比较 | `"10" > "9"` 会判 false |
| `expected` | 不做变量替换 | `${expectCode}` 原样参与比较 |
| `tb_execution_assertion.expected` | `VARCHAR(500)` | 存不下 JSON Schema |

## 3. 设计目标

**做**：

- 补齐数值、区间、正则、长度、结构（JSON Schema）五类断言
- 实现前端已预留的 `time` 类型
- 期望值支持变量引用
- 断言通过后可直接产出变量（`saveAs`），与变量池打通
- 老断言数据零迁移、行为不变

**不做**（避免过度设计）：

- 断言间的 AND/OR 逻辑组合（用多条断言 + 全部通过即为 AND，OR 场景罕见）
- 脚本断言（属于「脚本步骤」独立需求，见 `docs/api-component-design.md` 后续规划）
- 断言重试、断言级超时

## 4. 断言模型

### 4.1 JSON 结构（向后兼容）

原有字段完全保留，新增字段全部可选：

```json
{
  "type": "jsonPath",
  "path": "$.data.items[0].price",
  "operator": "gte",
  "expected": "99.9",
  "valueType": "number",
  "label": "商品价格不低于 99.9"
}
```

需要「先加工再比较」或「断言同时产出变量」时：

```json
{
  "type": "jsonPath",
  "path": "$.data.items",
  "transform": "length",
  "operator": "gt",
  "expected": "0",
  "saveAs": "itemCount",
  "label": "至少一条记录，并把条数留给后续步骤"
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `type` | 是 | `status` / `jsonPath` / `header` / `body` / `time` / `schema` |
| `path` | 视类型 | `jsonPath` 表达式、响应头名；`status`/`body`/`time`/`schema` 不需要 |
| `transform` | 否 | `none`（默认）/ `length` / `index` / `first`，比较前对 `actual` 变换一次 |
| `transformArg` | 仅 `index` | 要查找的子串；`index` 返回首次出现的下标，未找到为 `-1` |
| `operator` | 否 | 缺省 `eq`，与现行为一致 |
| `expected` | 视操作符 | 期望值，支持 `${var}` |
| `expected2` | 仅 `between` | 区间上限 |
| `valueType` | 否 | `auto`（默认）/ `number` / `string` / `boolean` / `json` |
| `schema` | 仅 `schema` | JSON Schema 文本（Draft 7） |
| `saveAs` | 否 | 断言**通过**时把变换后的 `actual` 写入变量池，后续步骤用 `${saveAs}` 引用；不通过不写。变量名规则与 `stepType=3` 的 `variableName` 共用一套校验 `^[A-Za-z_][A-Za-z0-9_]*$` |
| `label` | 否 | 报告展示用别名，空则自动拼接描述 |
| `enabled` | 否 | 默认 `true`，便于临时停用单条断言 |

### 4.2 类型 × 操作符矩阵（`transform` 见 4.2.1）

| 操作符 | 语义 | status | jsonPath | header | body | time | schema |
|---|---|---|---|---|---|---|---|
| `eq` | 等于 | ✓ | ✓ | ✓ | ✓ | ✓ | — |
| `notEq` | 不等于 | ✓ | ✓ | ✓ | ✓ | ✓ | — |
| `contains` | 包含子串 | — | ✓ | ✓ | ✓ | — | — |
| `notContains` | 不包含 | — | — | ✓ | ✓ | — | — |
| `exists` | 存在且非空串（保留旧语义） | — | ✓ | ✓ | ✓ | — | — |
| `notExists` | 不存在或为空串 | — | ✓ | ✓ | ✓ | — | — |
| `notBlank` | 非 null 且非空白 | — | ✓ | ✓ | ✓ | — | — |
| `gt` `gte` `lt` `lte` | 数值比较 | ✓ | ✓ | — | — | ✓ | — |
| `between` | 闭区间 | ✓ | ✓ | — | — | ✓ | — |
| `regex` | 正则匹配 | — | ✓ | ✓ | ✓ | — | — |
| `in` `notIn` | 枚举（逗号分隔） | — | ✓ | ✓ | — | — | — |
| `isNull` `isNotNull` | 空值判断 | — | ✓ | — | — | — | — |
| `valid` | 结构校验 | — | — | — | — | — | ✓ |

> `schema` 类型不看 `operator`，配置了即执行校验，`passed` 由校验结果决定。
>
> 长度类断言**不再单独占操作符**：原设计的 `lengthEq` / `lengthGt` / `lengthLt` 已取消（从未实现、库中无历史数据），统一改用 `transform=length` + 普通比较操作符表达。理由见 4.2.1 与附录 A。

#### 4.2.1 `transform` 与操作符正交

「先加工再比较」的场景不再把动词塞进操作符，而是拆成独立的 `transform` 步骤：

| `transform` | 作用 | 配置示例 |
|---|---|---|
| `none`（默认） | 不加工，直接比较原值 | `{"path":"$.code","operator":"eq","expected":"200"}` |
| `length` | 数组元素个数 / 字符串长度 / 对象字段数 | `{"path":"$.data.items","transform":"length","operator":"gt","expected":"0"}` |
| `index` | 子串首次出现的下标，未找到为 `-1` | `{"path":"$.data.url","transform":"index","transformArg":"/api","operator":"gte","expected":"0"}` |
| `first` | 取数组首元素，再参与比较 | `{"path":"$.data.items","transform":"first","operator":"exists"}` |

这样操作符回到纯粹的「比较语义」（`eq/gt/between/regex/in` 共 17 个），不再随数据类型线性膨胀。若沿用旧写法，每新增一种加工方式（取长度、取下标、取首元素、取字段数）都要复制一套比较操作符，枚举会变成 `加工方式 × 比较方式` 的笛卡尔积。

> `index` 需要「找哪个子串」这个参数，而比较用的 `expected` 已被占用，所以单独引入 `transformArg`。这正是外部方案里「字符串索引」只给一个「查找字符」字段装不下的地方（见附录 A）。


### 4.3 比较语义（类型感知）

这是本次改造的核心。规则按优先级：

```
0. 先按 transform 对 actual 做一次变换（none / length / index / first）
1. valueType 显式指定时，按指定类型强转后比较（转失败 → 断言失败，message 说明类型不匹配）
2. 双方都能解析为 BigDecimal → 数值比较（BigDecimal，避免 double 精度问题）
3. 双方都是 Boolean → 布尔比较
4. 其余 → 字符串比较（trim 后）
```

`transform` 必须在类型判断**之前**执行：`transform=length` 之后 actual 一定是 `Integer`，`valueType` 若填了 `string` 会被强转成字符串再比，属于用户配置错误，应在保存时就提示（`length` 与 `valueType=string` 互斥）。`transform` 作用于 `null` 时（路径不存在）直接判失败，message 写「取值表达式未取到值」，不要静默变换成 `0`。

对 `gt`/`gte`/`lt`/`lte`/`between`：**强制数值比较**，任一方无法解析为数字直接判失败并给出明确 message，不做静默降级为字符串比较（否则 `"abc" > "10"` 会给出荒谬结果）。

`actual` 的获取要从 `String.valueOf` 改为保留原始 `Object`：

```java
// 现在
private String readJsonPath(String body, String path) {
    Object value = JsonPath.read(body, path);
    return value == null ? null : String.valueOf(value);
}

// 改为
private Object readJsonPathValue(String body, String path) { ... }   // 返回 Object
```

`AssertionResultVO.actual` 仍为 `String`（落库方便），在生成结果时再 `stringify`，但**比较发生在 stringify 之前**。

空值相关的四个操作符语义要区分清楚，避免用户混用：

| 操作符 | 判定 | 空串 `""` | `null` | `[]` / `{}` |
|---|---|---|---|---|
| `exists` | 可解析、非 null、非空串 | 不通过 | 不通过 | 通过 |
| `notExists` | 与 `exists` 相反 | 通过 | 通过 | 不通过 |
| `isNull` / `isNotNull` | 只看是否为 null | `isNotNull` 通过 | `isNull` 通过 | `isNotNull` 通过 |
| `notBlank` | 非 null 且 `trim()` 后非空 | 不通过 | 不通过 | 通过 |

`exists` **保留旧语义**（空串视为不存在），与改造前 `actual != null && !actual.isEmpty()` 完全一致，存量用例结果不变；需要「仅判 null」时用 `isNotNull`，需要「必须非空白」时用 `notBlank`。

## 5. 后端改造

### 5.1 AssertionEngine 重构

保持 `@Component`，内部按职责拆私有方法，对外签名扩一个参数：

```java
public AssertionResultVO evaluate(Map<String, Object> assertion,
                                  int statusCode,
                                  Map<String, String> respHeaders,
                                  String respBody,
                                  long durationMs)          // 新增：耗时断言用
```

主流程：

```java
switch (type) {
    case "status"  -> evaluateValue(assertion, statusCode, builder);
    case "time"    -> evaluateValue(assertion, durationMs, builder);
    case "header"  -> evaluateValue(assertion, respHeaders.get(path), builder);
    case "jsonPath"-> evaluateValue(assertion, readJsonPathValue(respBody, path), builder);
    case "body"    -> evaluateValue(assertion, respBody, builder);
    case "schema"  -> evaluateSchema(assertion, respBody, builder);
    default        -> fail(builder, "未知断言类型：" + type);
}
```

`evaluateValue` 先用 `transform` 把 actual 变换一次（`none` / `length` / `index` / `first`，`index` 读 `transformArg`），再按 `operator` 分派到 `compareEq` / `compareNumeric` / `compareRegex` / `compareEnum` / `compareNull`。变换逻辑集中在 `ValueComparator#applyTransform`，`AssertionEngine` 不感知细节。

为控制单文件体积，建议拆出两个包内可见的辅助类：

- `AssertionOperator`（枚举）：定义操作符、适用类型、是否需要 expected，供前后端共用语义
- `ValueComparator`：只负责「两个 Object + operator → 是否通过 + message」

`AssertionEngine` 保留编排职责，代码量控制在 150 行内。

### 5.2 执行链路改动

`ExecuteServiceImpl`：

```java
// 1. runAssertions 增加 resolver 与 duration
private List<AssertionResultVO> runAssertions(String assertionsJson, int statusCode,
        Map<String, String> respHeaders, String respBody, long durationMs,
        VariableResolver resolver) { ... }

// 2. expected / expected2 做变量替换后再交给引擎
List<Map<String, Object>> parsed = parseArray(assertionsJson);
for (Map<String, Object> a : parsed) {
    if (a.get("expected") != null)  a.put("expected",  resolver.resolve(String.valueOf(a.get("expected"))));
    if (a.get("expected2") != null) a.put("expected2", resolver.resolve(String.valueOf(a.get("expected2"))));
    results.add(assertionEngine.evaluate(a, statusCode, respHeaders, respBody, durationMs));
}

// 3. 调用处传 resp.getDurationMs()，异常分支用 System.currentTimeMillis() - start 兜底

// 4. saveAs：断言通过才写变量池（不通过不写，避免后续步骤拿到脏值）
for (int i = 0; i < results.size(); i++) {
    AssertionResultVO r = results.get(i);
    Object saveAs = parsed.get(i).get("saveAs");
    if (r.isPassed() && saveAs != null && !String.valueOf(saveAs).isBlank()) {
        variables.put(String.valueOf(saveAs), r.getActual());
    }
}
```

`saveAs` 写入的变量与 `stepType=3`（生成变量）共用同一个变量池，后续步骤统一用 `${var}` 引用，执行报告里不需要额外区分来源。

注意：`saveAs` 只在**断言通过**时写入。不通过时该变量不存在，后续步骤引用会解析为空——这是刻意的，避免「断言失败但流程继续跑出假成功」。如果需要「不管成败都取到值」，用 `stepType=3` 的响应提取，不要用 `saveAs`。

注意：`enabled=false` 的断言直接跳过，不产生结果行也不落库。

### 5.3 新增依赖

```xml
<dependency>
    <groupId>com.networknt</groupId>
    <artifactId>json-schema-validator</artifactId>
    <version>1.5.6</version>   <!-- 以当前最新稳定版为准 -->
</dependency>
```

约 1MB，基于 Jackson，无额外传递依赖。选它而非 `everit-org/json-schema` 的原因是后者已停止维护。

Schema 校验结果需要把 `JsonSchemaFactory` 缓存成静态字段（构建开销较大，不要每次 new）。校验失败时把第一条 `ValidationMessage` 的 `getMessage()` + `getInstanceLocation()` 拼进 message，便于定位。

## 6. 数据库变更

新增一个迁移脚本 `db/migration_v6_assertion_extend.sql`：

```sql
-- 期望值/实际值可能承载 JSON Schema 或长响应文本，500 不够
ALTER TABLE `tb_execution_assertion`
    MODIFY COLUMN `expected` TEXT DEFAULT NULL COMMENT '期望值（schema 类型时为 Schema 文本）',
    MODIFY COLUMN `actual`   TEXT DEFAULT NULL COMMENT '实际值';

-- 报告展示用别名，便于"商品价格不低于99.9"这种可读描述
ALTER TABLE `tb_execution_assertion`
    ADD COLUMN `label` VARCHAR(200) DEFAULT NULL COMMENT '断言别名' AFTER `path`;
```

**不需要新增表**：断言规则仍在 `tb_case_step.assertions` / `tb_api_component_step.assertions`（JSON 列，无长度限制），新字段直接作为 JSON 属性存储。

`ExecutionAssertion` 实体同步加 `label` 字段；`AssertionResultVO` 也加 `label`。

> 存量库需要手工执行该脚本；新库直接并入 `schema.sql`。部署时注意与现有迁移脚本的执行顺序。

## 7. 前端改造

### 7.1 先抽公共组件

**核实结论（2026-11-25 更正）**：`case/edit.vue` 有完整的断言编辑界面（模板 265–315 行）；`base/component/edit.vue` **只有 `serializeAssertions` / `parseAssertions` 两个函数，没有编辑界面**，另有一段复制过来未被引用的 `.assertion-*` 样式。所以不是「两份重复 UI」，而是「一份 UI + 一份悬空的读写逻辑」。详细盘点与处理方案见 `docs/assertion-phase3-frontend.md` 第 1、6.2 节。

本次改造要新增 6 种类型、17 个操作符，外加 `transform` / `saveAs`，单行版面已放不下，必须新建一套编辑器：

先抽 `components/AssertionEditor.vue`：

```
props:  modelValue: AssertionItem[]
emits:  update:modelValue
内部：类型下拉、按类型联动的操作符下拉、path 输入、expected/expected2/schema 输入、启用开关
```

两个编辑页替换为 `<AssertionEditor v-model="activeStep.assertions" />`，同时删掉各自的 4 个辅助函数。

### 7.2 类型定义

```ts
export type AssertionType = 'status' | 'jsonPath' | 'header' | 'body' | 'time' | 'schema'

export type AssertionTransform = 'none' | 'length' | 'index' | 'first'

export type AssertionOperator =
  | 'eq' | 'notEq' | 'contains' | 'notContains' | 'exists' | 'notExists'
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

操作符从原设计的 20 个收敛到 17 个（去掉 `lengthEq` / `lengthGt` / `lengthLt`），新增的 `transform` 承担这一层职责。

### 7.3 交互要点

- 操作符下拉按 `type` 过滤，避免配出无意义的组合（如 `header` + `gte`）
- 选中 `between` 才显示第二个输入框
- 选中 `schema` 用 `el-input type="textarea"`（6 行），并提供「格式化」按钮（`JSON.parse` + `stringify(null,2)`）
- `expected` 输入框旁加提示：支持 `${变量}`
- `valueType` 默认 `auto`，折叠在「高级」里，不干扰主流程
- 每条断言右侧增加启用开关（`enabled`），默认开
- `transform` 默认 `none`，与 `valueType` 一起收在「高级」折叠区；选 `length` 时把 `expected` 的 placeholder 换成「期望长度，填整数」，选 `index` 时在旁边多出一个 `transformArg` 输入框（提示「要找的子串」）
- `saveAs` 也在高级区，placeholder「通过后写入变量名，如 itemCount」，失焦时按 `^[A-Za-z_][A-Za-z0-9_]*$` 校验并即时提示
- 保存时做一次组合校验：`transform=length` 不允许同时配 `valueType=string`（见 4.3）

### 7.4 报告页

`StepExecuteVO.assertResults` 已能带回结果，只需展示时优先用 `label`，没有则用现有 `type + path + operator` 拼接。失败时把 `expected` / `actual` 并排展示，`actual` 为 `null` 时显示 `<空>` 而非字符串 `"null"`。

> 实测断言结果共有 **4 个展示点**（`execute/report.vue`、`case/index.vue`、`case/edit.vue` 调试抽屉、`component/edit.vue` 调试抽屉），四处各改会出现中英文混排，需抽 `AssertionResultTable.vue` 统一。完整方案见 `docs/assertion-phase3-frontend.md` 第 2.1、8.3 节。

## 8. 兼容性

| 场景 | 处理 |
|---|---|
| 存量断言只有 `{type,path,operator,expected}` | 新引擎全部兼容，`valueType` 缺省 `auto`、`enabled` 缺省 `true` |
| 存量 `operator` 缺失 | 与现行为一致，默认 `eq` |
| 存量报告里的 `tb_execution_assertion` | 只改列类型为 TEXT，数据无损 |
| 前端解析老 JSON | `parseAssertions` 原样透传，无需转换 |
| `time` 类型 | 前端虽有类型声明但从未产出过数据，无历史包袱 |
| `transform` / `transformArg` / `saveAs` 缺省 | 分别为 `none` / 空 / 空，行为与改造前完全一致；三者在老 JSON 里不存在，无需迁移 |
| 原设计的 `lengthEq` / `lengthGt` / `lengthLt` | **从未实现、库中无任何历史数据**，直接取消，改由 `transform=length` 表达，无需兼容映射 |

**行为变更点（需评审确认）**：

- `exists` 对空字符串的判定：**已决策——保留旧语义**。空串仍视为「不存在」（与原 `!isEmpty()` 一致），确保存量用例执行结果不变；另新增 `notBlank` 操作符满足「必须非空」的新场景，二者并存。
- `gt/lt` 遇到非数字从"静默 false"改为"失败并提示类型错误"，message 更明确但报告文案会变。

## 9. 测试方案

**单元测试** `AssertionEngineTest`，用 JUnit5 + 参数化：

- 每个操作符 × 每种类型至少 1 正 1 反
- 边界：`null`、空串、`0`、负数、小数、超长数字（`99999999999999999999`）、嵌套数组
- 类型感知：`10 vs "10"`、`"abc" vs 10`（gt 应失败且有明确 message）、`true vs "true"`
- JSONPath：路径不存在、取到 `null`、取到数组、取到对象
- Schema：合法、缺必填字段、类型错、格式错（`format: email`）

**集成验证**：起后端 + 真实 MySQL，跑一条含全部新类型的用例，核对 `tb_execution_assertion` 落库与报告页展示。

**回归**：用现有用例（含老断言）执行一遍，比对改造前后 `passed` 结果完全一致。

## 10. 实施计划

| 阶段 | 内容 | 涉及文件 | 预估 |
|---|---|---|---|
| 1 | 操作符扩展 + 类型感知比较 + `transform` + `time` + 变量引用 + `saveAs` | `AssertionEngine`、新增 `AssertionOperator` / `ValueComparator`、`ExecuteServiceImpl` | 1～1.5 天 |
| 2 | JSON Schema 校验 + 落库列加宽 → **详见 [`docs/assertion-phase2-json-schema.md`](assertion-phase2-json-schema.md)** | `AssertionEngine`、新增 `SchemaValidator`、`pom.xml`、`migration_v6`、`ExecutionAssertion` | 2 天 |
| 3 | 前端抽 `AssertionEditor` + 展示统一 → **详见 [`docs/assertion-phase3-frontend.md`](assertion-phase3-frontend.md)** | `components/AssertionEditor.vue`、`AssertionResultTable.vue`、两个 edit 页、`types.ts` | 1.5 天 |

阶段 1 完成即可覆盖 80% 的实际需求，且不引入任何新依赖，建议作为第一批交付。

## 11. 风险与取舍

| 风险 | 说明 | 对策 |
|---|---|---|
| 类型推断歧义 | `"001"` 既像数字又像字符串 | `valueType` 可显式锁定；数值操作符才强制转数字，`eq` 保持字符串语义 |
| Schema 校验性能 | 每次校验都构建 validator | `JsonSchemaFactory` 静态复用，Schema 文本按 hash 缓存 |
| 前端组件抽取影响面 | 两个编辑页改动，回归范围变大 | 抽取时先保持 DOM 结构不变，仅换数据流，分两次提交 |
| 断言数量爆炸 | 用户可能配几十条 | 报告页折叠展示，默认只展开失败项 |

## 12. 决策记录与待确认问题

### 已决策（2026-11-25）

1. **`exists` 保留旧语义**：空字符串仍视为「不存在」，存量用例结果不变；新增 `notBlank` 操作符承载「必须非空」的新场景。
2. **实施节奏**：先评审方案，暂不动代码。
3. **取消 `lengthEq` / `lengthGt` / `lengthLt`，改用 `transform`**（2026-11-25）：这三个操作符本质是把「数据变换」塞进了「比较方式」，后续再加取下标、取首元素就会枚举爆炸。改为 `transform`（`none`/`length`/`index`/`first`）+ 普通比较操作符，操作符收敛到 17 个。
4. **新增 `saveAs`（断言即提取）**（2026-11-25）：借鉴外部平台的「变量名」设计，断言通过后把值写入变量池，后续步骤用 `${var}` 引用，替代一部分 `stepType=3` 的场景。
5. **新增 `transformArg`**（2026-11-25）：`transform=index` 需要「找哪个子串」这个入参，不能和比较用的 `expected` 复用同一字段。

### 待确认

1. `between` 的区间是否包含端点（当前设计为闭区间）？
2. JSON Schema 是否限制 Draft 版本（建议仅支持 Draft 7，避免用户贴 2020-12 关键字导致误判）？
3. 是否需要「断言失败即中断后续步骤」的步骤级开关？（当前一律继续执行，属执行引擎范畴，可另开需求）
4. `saveAs` 写入的变量是否需要在执行报告里单独标记来源（便于排查「变量为什么是空」）？

---

## 附录 A：外部平台断言模式对比（2026-11-25）

来源：用户提供的截图。表单字段为 **变量名、比较类型（8 个选项）、取值表达式、查找字符、逻辑运算、是否禁用**；比较类型选项：逻辑计算 / 正则 / 字符串包含 / 字符串不包含 / 数组长度 / 字符长度 / 字符串索引 / 集合in。

### A.1 该模式的运行语义（推测）

```
actual = eval(取值表达式)
switch (比较类型):
  逻辑计算              → cmp(actual, 逻辑运算, 查找字符)
  正则/包含/不包含/集合in → 匹配类判断（查找字符作为模式/子串）
  数组长度/字符长度/索引  → cmp(变换后的值, 逻辑运算, 查找字符)
if 通过: vars[变量名] = actual
```

即：**一条规则同时承担「断言」与「提取变量」两件事**，并用一个扁平枚举同时表达了「取值方式 / 数据变换 / 比较方式」三种职责。

### A.2 与本方案的差异

| 维度 | 外部平台（截图） | 本方案 |
|---|---|---|
| 规则维度 | 单枚举 8 值 | `type`(6) × `transform`(4) × `operator`(17) 正交 |
| 职责划分 | 取值、变换、比较混在枚举里 | 三者拆开，前端按 type 联动过滤 |
| 期望值 | 单字段「查找字符」，字符串语义 | `expected` + `expected2` + `valueType` |
| 类型语义 | 无类型系统，靠算子绕开 | BigDecimal 优先，数值操作符强制转换 |
| 变量产出 | 内置（变量名必填） | `saveAs`（本次新增） |
| 报告信息 | 仅通过 / 失败 | `label` + `expected`/`actual` + message 落库 |
| 结构与性能 | 无 schema，耗时需表达式能取 | `schema` + `time` 显式支持 |
| 扩展方式 | 改枚举 + 改表单结构 | 加枚举值，表单结构不变 |

### A.3 取舍结论

**采纳**：`saveAs`（对应对方「变量名」）、`enabled`（对应「是否禁用」，本方案原本已有）、把「数据变换」独立成 `transform`。

**不采纳**：以扁平单枚举作为主干。它上手快（4 个输入框），但「正则 + 取长度」这类组合永远表达不出来，且每加一种变换都要扩枚举并改表单。

**作为反面参考的一个具体缺陷**：「字符串索引」需要「找哪个子串」和「期望下标」两个参数，而表单只给了一个「查找字符」，实际配置时只能靠猜或内部约定。本方案用 `transformArg` + `expected` 分开承载，避免同类问题。
