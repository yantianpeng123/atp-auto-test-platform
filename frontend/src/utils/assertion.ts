import type {
  AssertionItem,
  AssertionOperator,
  AssertionTransform,
  AssertionType
} from '@/api/types'

/**
 * 断言元数据与序列化工具。
 *
 * 这里是操作符/类型语义的**唯一前端来源**：编辑器的选项、保存前的校验、
 * 结果表格的中文映射都从这里取。新增操作符时需同步后端 AssertionOperator 枚举。
 */

export interface OperatorMeta {
  code: AssertionOperator
  label: string
  /** 是否需要期望值 */
  needsExpected: boolean
  /** 是否需要第二个期望值（仅 between） */
  needsSecond?: boolean
  /** 期望值输入框的额外提示 */
  hint?: string
}

export const OPERATOR_META: Record<AssertionOperator, OperatorMeta> = {
  eq: { code: 'eq', label: '等于', needsExpected: true },
  notEq: { code: 'notEq', label: '不等于', needsExpected: true },
  contains: { code: 'contains', label: '包含', needsExpected: true },
  notContains: { code: 'notContains', label: '不包含', needsExpected: true },
  exists: { code: 'exists', label: '存在', needsExpected: false },
  notExists: { code: 'notExists', label: '不存在', needsExpected: false },
  notBlank: { code: 'notBlank', label: '非空白', needsExpected: false },
  gt: { code: 'gt', label: '大于', needsExpected: true, hint: '填数字' },
  gte: { code: 'gte', label: '大于等于', needsExpected: true, hint: '填数字' },
  lt: { code: 'lt', label: '小于', needsExpected: true, hint: '填数字' },
  lte: { code: 'lte', label: '小于等于', needsExpected: true, hint: '填数字' },
  between: { code: 'between', label: '介于', needsExpected: true, needsSecond: true, hint: '填数字' },
  regex: { code: 'regex', label: '匹配正则', needsExpected: true, hint: '需匹配整个值' },
  in: { code: 'in', label: '属于', needsExpected: true, hint: '多个值用英文逗号分隔' },
  notIn: { code: 'notIn', label: '不属于', needsExpected: true, hint: '多个值用英文逗号分隔' },
  isNull: { code: 'isNull', label: '为空', needsExpected: false },
  isNotNull: { code: 'isNotNull', label: '不为空', needsExpected: false },
  valid: { code: 'valid', label: '符合结构', needsExpected: false }
}

export interface TypeMeta {
  type: AssertionType
  label: string
  /** 是否需要 path（JSONPath / 响应头名） */
  needsPath: boolean
  pathPlaceholder?: string
  /** 该类型可用的操作符，顺序即下拉顺序 */
  operators: AssertionOperator[]
  expectedPlaceholder?: string
}

export const TYPE_META: Record<AssertionType, TypeMeta> = {
  status: {
    type: 'status',
    label: '状态码',
    needsPath: false,
    operators: ['eq', 'notEq', 'gt', 'gte', 'lt', 'lte', 'between'],
    expectedPlaceholder: '期望状态码，如 200'
  },
  jsonPath: {
    type: 'jsonPath',
    label: '响应字段',
    needsPath: true,
    pathPlaceholder: 'JSONPath，如 $.code',
    operators: [
      'eq', 'notEq', 'contains', 'exists', 'notExists', 'notBlank',
      'gt', 'gte', 'lt', 'lte', 'between', 'regex', 'in', 'notIn', 'isNull', 'isNotNull'
    ],
    expectedPlaceholder: '期望值，支持 ${变量}'
  },
  header: {
    type: 'header',
    label: '响应头',
    needsPath: true,
    pathPlaceholder: '响应头名，如 Content-Type',
    operators: ['eq', 'notEq', 'contains', 'notContains', 'exists', 'notExists', 'notBlank', 'regex', 'in', 'notIn'],
    expectedPlaceholder: '期望值，支持 ${变量}'
  },
  body: {
    type: 'body',
    label: '响应体文本',
    needsPath: false,
    operators: ['eq', 'notEq', 'contains', 'notContains', 'exists', 'notExists', 'notBlank', 'regex'],
    expectedPlaceholder: '期望包含的文本'
  },
  time: {
    type: 'time',
    label: '响应耗时(ms)',
    needsPath: false,
    operators: ['eq', 'notEq', 'gt', 'gte', 'lt', 'lte', 'between'],
    expectedPlaceholder: '最大耗时(ms)，如 2000'
  },
  schema: {
    type: 'schema',
    label: '结构校验',
    needsPath: true,
    pathPlaceholder: '校验哪个节点，留空校验整个响应体',
    operators: ['valid'],
    expectedPlaceholder: ''
  }
}

export const TYPE_OPTIONS = (Object.keys(TYPE_META) as AssertionType[]).map((type) => ({
  value: type,
  label: TYPE_META[type].label
}))

export const TRANSFORM_OPTIONS: { value: AssertionTransform; label: string; hint: string }[] = [
  { value: 'none', label: '不加工', hint: '直接用取到的值比较' },
  { value: 'length', label: '取长度', hint: '数组元素数 / 文本长度 / 对象字段数' },
  { value: 'index', label: '取子串下标', hint: '首次出现的下标，未找到为 -1' },
  { value: 'first', label: '取首元素', hint: '取数组第一个元素再比较' }
]

export const VALUE_TYPE_OPTIONS = [
  { value: 'auto', label: '自动' },
  { value: 'number', label: '数字' },
  { value: 'string', label: '文本' },
  { value: 'boolean', label: '布尔' },
  { value: 'json', label: 'JSON' }
] as const

/** 各类型允许落库的字段：序列化时按此白名单裁剪，避免 JSON 里出现无意义字段 */
const TYPE_FIELDS: Record<AssertionType, (keyof AssertionItem)[]> = {
  status: ['type', 'operator', 'expected', 'expected2', 'valueType', 'enabled', 'label'],
  jsonPath: [
    'type', 'path', 'transform', 'transformArg', 'operator',
    'expected', 'expected2', 'valueType', 'saveAs', 'label', 'enabled'
  ],
  header: ['type', 'path', 'operator', 'expected', 'valueType', 'label', 'enabled'],
  body: ['type', 'operator', 'expected', 'valueType', 'label', 'enabled'],
  time: ['type', 'operator', 'expected', 'expected2', 'valueType', 'label', 'enabled'],
  schema: ['type', 'path', 'schema', 'label', 'enabled']
}

/** 新建一条断言，操作符取该类型第一个合法值 */
export function createAssertion(type: AssertionType = 'status'): AssertionItem {
  const meta = TYPE_META[type]
  return { type, operator: meta.operators[0], enabled: true }
}

export function operatorOptionsFor(type: AssertionType): OperatorMeta[] {
  const meta = TYPE_META[type]
  if (!meta) return []
  return meta.operators.map((code) => OPERATOR_META[code])
}

export function operatorLabel(code?: string | null): string {
  if (!code) return '等于'
  return OPERATOR_META[code as AssertionOperator]?.label ?? code
}

export function typeLabel(type?: string | null): string {
  if (!type) return '未知'
  return TYPE_META[type as AssertionType]?.label ?? type
}

/**
 * 解析后端存的 JSON。老数据只有 type/path/operator/expected 也能正常回显；
 * 补上默认值后交给编辑器，避免界面上出现 undefined。
 */
export function parseAssertions(json: string | null | undefined): AssertionItem[] {
  if (!json) return []
  try {
    const arr = JSON.parse(json)
    if (!Array.isArray(arr)) return []
    return arr
      .filter((item) => item && typeof item === 'object')
      .map((item) => {
        const type = (item.type ?? 'status') as AssertionType
        const meta = TYPE_META[type]
        const operator = item.operator as AssertionOperator | undefined
        const fallback = meta?.operators[0] ?? 'eq'
        return {
          ...item,
          type,
          operator: operator && meta?.operators.includes(operator) ? operator : fallback,
          enabled: item.enabled !== false
        } as AssertionItem
      })
  } catch {
    return []
  }
}

/**
 * 按类型白名单序列化。
 * 空字符串/undefined 不落库；enabled 为 true 时省略（默认值），减少噪音。
 */
export function serializeAssertions(list: AssertionItem[]): string | undefined {
  if (!list || list.length === 0) return undefined
  const out = list
    .filter((a) => a && a.type)
    .map((a) => {
      const fields = TYPE_FIELDS[a.type] ?? ['type']
      const obj: Record<string, unknown> = {}
      for (const field of fields) {
        const value = a[field]
        if (value === undefined || value === null) continue
        if (typeof value === 'string' && value.trim() === '') continue
        if (field === 'enabled' && value === true) continue
        if (field === 'transform' && value === 'none') continue
        if (field === 'valueType' && value === 'auto') continue
        obj[field] = value
      }
      return obj
    })
  return out.length > 0 ? JSON.stringify(out) : undefined
}

const SAVE_AS_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/
const MAX_SCHEMA_LENGTH = 64 * 1024

/**
 * 单条断言的合法性校验，返回错误描述列表（空数组表示通过）。
 * index 用于拼「第 N 条」的提示。
 */
export function validateAssertion(item: AssertionItem, index: number): string[] {
  const errors: string[] = []
  const prefix = `第 ${index + 1} 条断言`
  const meta = TYPE_META[item.type]
  if (!meta) {
    errors.push(`${prefix}的类型无法识别`)
    return errors
  }

  if (meta.needsPath && !item.path?.trim()) {
    errors.push(`${prefix}缺少${item.type === 'header' ? '响应头名' : '路径'}`)
  }
  if (item.type === 'schema') {
    if (!item.schema?.trim()) {
      errors.push(`${prefix}缺少 Schema 内容`)
    } else if (item.schema.length > MAX_SCHEMA_LENGTH) {
      errors.push(`${prefix}的 Schema 超过 64KB`)
    }
  } else {
    const op = item.operator ? OPERATOR_META[item.operator] : undefined
    if (!op) {
      errors.push(`${prefix}的操作符无法识别`)
    } else if (op.needsExpected && !String(item.expected ?? '').trim()) {
      errors.push(`${prefix}缺少期望值`)
    }
    if (op?.needsSecond && !String(item.expected2 ?? '').trim()) {
      errors.push(`${prefix}缺少区间上限`)
    }
  }

  if (item.transform === 'index' && !item.transformArg?.trim()) {
    errors.push(`${prefix}选择了「取子串下标」但没填要找的子串`)
  }
  if (item.transform === 'length' && item.valueType === 'string') {
    errors.push(`${prefix}「取长度」与值类型「文本」冲突，长度结果应配数字或自动`)
  }
  if (item.saveAs?.trim() && !SAVE_AS_PATTERN.test(item.saveAs.trim())) {
    errors.push(`${prefix}的变量名不合法（字母或下划线开头，只含字母数字下划线）`)
  }
  return errors
}

/** 结果展示用：优先 label，否则「中文类型 + 路径」 */
export function describeAssertion(item: AssertionItem): string {
  if (item.label?.trim()) return item.label.trim()
  const meta = TYPE_META[item.type]
  const base = meta?.label ?? item.type
  return item.path?.trim() ? `${base} ${item.path.trim()}` : base
}
