<template>
  <div class="assertion-editor">
    <div v-if="items.length === 0" class="empty-tip">
      还没有断言，添加一条来判断响应是否符合预期
    </div>

    <div
      v-for="(item, idx) in items"
      :key="keyOf(item)"
      class="assertion-item"
      :class="{ 'is-disabled': item.enabled === false }"
    >
      <div class="main-row">
        <el-select
          v-model="item.type"
          size="small"
          class="w-type"
          :disabled="disabled"
          @change="onTypeChange(item)"
        >
          <el-option v-for="opt in TYPE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>

        <el-input
          v-if="pathVisible(item)"
          v-model="item.path"
          size="small"
          class="w-path"
          :disabled="disabled"
          :placeholder="TYPE_META[item.type]?.pathPlaceholder"
        />

        <el-select
          v-if="item.type !== 'schema'"
          v-model="item.operator"
          size="small"
          class="w-op"
          :disabled="disabled"
        >
          <el-option
            v-for="op in operatorOptionsFor(item.type)"
            :key="op.code"
            :label="op.label"
            :value="op.code"
          />
        </el-select>

        <template v-if="showExpected(item)">
          <el-input
            v-model="item.expected"
            size="small"
            class="w-expected"
            :disabled="disabled"
            :placeholder="expectedPlaceholder(item)"
          />
          <template v-if="needsSecond(item)">
            <span class="range-sep">~</span>
            <el-input
              v-model="item.expected2"
              size="small"
              class="w-expected"
              :disabled="disabled"
              placeholder="上限"
            />
          </template>
        </template>

        <el-switch
          v-model="item.enabled"
          size="small"
          :active-value="true"
          :inactive-value="false"
          :disabled="disabled"
          class="w-switch"
        />
        <el-button link size="small" :disabled="disabled" @click="toggleAdvanced(idx)">
          {{ expanded.includes(idx) ? '收起' : '高级' }}
        </el-button>
        <el-button
          link
          type="danger"
          size="small"
          :icon="Delete"
          :disabled="disabled"
          @click="remove(idx)"
        />
      </div>

      <div v-if="item.type === 'schema'" class="schema-row">
        <el-input
          v-model="item.schema"
          type="textarea"
          :rows="6"
          class="code-textarea"
          :disabled="disabled"
          placeholder='粘贴 JSON Schema，例如 {"type":"object","required":["code"]}'
        />
        <div class="schema-bar">
          <el-button link size="small" :disabled="disabled" @click="formatSchema(item)">格式化</el-button>
          <span class="schema-count" :class="{ over: (item.schema?.length ?? 0) > SCHEMA_LIMIT }">
            {{ item.schema?.length ?? 0 }} 字符
          </span>
        </div>
      </div>

      <div v-if="expanded.includes(idx)" class="advanced-row">
        <div class="adv-field">
          <span class="adv-label">加工</span>
          <el-select v-model="item.transform" size="small" class="adv-control" :disabled="disabled">
            <el-option
              v-for="opt in TRANSFORM_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>

        <div v-if="item.transform === 'index'" class="adv-field">
          <span class="adv-label">找哪个子串</span>
          <el-input
            v-model="item.transformArg"
            size="small"
            class="adv-control"
            :disabled="disabled"
            placeholder="如 /api"
          />
        </div>

        <div class="adv-field">
          <span class="adv-label">值类型</span>
          <el-select v-model="item.valueType" size="small" class="adv-control" :disabled="disabled">
            <el-option
              v-for="opt in VALUE_TYPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>

        <div class="adv-field">
          <span class="adv-label">通过后存为变量</span>
          <el-input
            v-model="item.saveAs"
            size="small"
            class="adv-control"
            :disabled="disabled"
            placeholder="如 itemCount"
            @blur="checkSaveAs(item, idx)"
          />
        </div>

        <div class="adv-field">
          <span class="adv-label">断言别名</span>
          <el-input
            v-model="item.label"
            size="small"
            class="adv-control"
            :disabled="disabled"
            placeholder="报告里显示的名字"
          />
        </div>

        <div v-if="saveAsErrors[idx]" class="field-error">{{ saveAsErrors[idx] }}</div>
      </div>
    </div>

    <el-button v-if="!disabled" type="primary" link size="small" :icon="Plus" @click="add">
      添加断言
    </el-button>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import type { AssertionItem } from '@/api/types'
import {
  TYPE_META,
  TYPE_OPTIONS,
  TRANSFORM_OPTIONS,
  VALUE_TYPE_OPTIONS,
  createAssertion,
  operatorOptionsFor
} from '@/utils/assertion'

const props = withDefaults(defineProps<{
  modelValue: AssertionItem[]
  disabled?: boolean
}>(), {
  disabled: false
})

const emit = defineEmits<{
  (e: 'update:modelValue', value: AssertionItem[]): void
}>()

const SCHEMA_LIMIT = 64 * 1024

const expanded = ref<number[]>([])
const saveAsErrors = reactive<Record<number, string>>({})

/**
 * 不持有副本：直接作用于父级传入的数组，避免父子两份数据不同步导致回显错乱。
 */
const items = computed<AssertionItem[]>(() => props.modelValue ?? [])

/** 稳定 key：按对象身份分配，删除中间项时不会让后续输入框串位 */
const uidMap = new WeakMap<object, number>()
let uidSeed = 0
function keyOf(item: AssertionItem): number {
  let id = uidMap.get(item)
  if (id === undefined) {
    id = ++uidSeed
    uidMap.set(item, id)
  }
  return id
}

function sync(): void {
  emit('update:modelValue', items.value)
}

function pathVisible(item: AssertionItem): boolean {
  return !!TYPE_META[item.type]?.needsPath
}

function showExpected(item: AssertionItem): boolean {
  if (item.type === 'schema') return false
  const op = operatorOptionsFor(item.type).find((o) => o.code === item.operator)
  return op ? op.needsExpected : true
}

function needsSecond(item: AssertionItem): boolean {
  if (item.type === 'schema') return false
  const op = operatorOptionsFor(item.type).find((o) => o.code === item.operator)
  return !!op?.needsSecond
}

function expectedPlaceholder(item: AssertionItem): string {
  if (item.transform === 'length') return '期望长度，填整数'
  if (item.transform === 'index') return '期望下标，未找到为 -1'
  const op = operatorOptionsFor(item.type).find((o) => o.code === item.operator)
  if (op?.hint) return op.hint
  return TYPE_META[item.type]?.expectedPlaceholder ?? '期望值'
}

/** 类型切换时不清空已填内容，只在当前操作符对新类型非法时换成第一个合法值 */
function onTypeChange(item: AssertionItem): void {
  if (item.type === 'schema') {
    item.operator = 'valid'
    return
  }
  const allowed = TYPE_META[item.type]?.operators ?? []
  if (!item.operator || !allowed.includes(item.operator)) {
    item.operator = allowed[0]
  }
  if (!item.transform) {
    item.transform = 'none'
  }
}

function toggleAdvanced(index: number): void {
  const pos = expanded.value.indexOf(index)
  if (pos >= 0) {
    expanded.value.splice(pos, 1)
  } else {
    expanded.value.push(index)
  }
}

function add(): void {
  if (props.disabled) return
  items.value.push(createAssertion('status'))
  sync()
}

function remove(index: number): void {
  if (props.disabled) return
  items.value.splice(index, 1)
  delete saveAsErrors[index]
  const pos = expanded.value.indexOf(index)
  if (pos >= 0) expanded.value.splice(pos, 1)
  sync()
}

function formatSchema(item: AssertionItem): void {
  const text = item.schema?.trim()
  if (!text) return
  try {
    item.schema = JSON.stringify(JSON.parse(text), null, 2)
  } catch {
    ElMessage.warning('Schema 不是合法 JSON，无法格式化')
  }
}

function checkSaveAs(item: AssertionItem, index: number): void {
  const name = item.saveAs?.trim()
  if (!name) {
    delete saveAsErrors[index]
    return
  }
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) {
    saveAsErrors[index] = '变量名需字母或下划线开头，只含字母数字下划线'
    return
  }
  delete saveAsErrors[index]
}
</script>

<style scoped>
.assertion-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.empty-tip {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}

.assertion-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.assertion-item.is-disabled {
  opacity: 0.5;
}

.main-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.w-type {
  width: 118px;
  flex: none;
}

.w-path {
  flex: 1 1 160px;
  min-width: 130px;
}

.w-op {
  width: 112px;
  flex: none;
}

.w-expected {
  flex: 1 1 140px;
  min-width: 110px;
}

.w-switch {
  flex: none;
}

.range-sep {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.schema-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.schema-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.schema-count {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}

.schema-count.over {
  color: var(--el-color-danger);
}

.advanced-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
  padding: 8px 10px;
  background: var(--el-fill-color-lighter);
  border-radius: 4px;
}

.adv-field {
  display: flex;
  align-items: center;
  gap: 6px;
}

.adv-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.adv-control {
  width: 150px;
}

.field-error {
  width: 100%;
  font-size: 12px;
  color: var(--el-color-danger);
}

.code-textarea :deep(textarea) {
  font-family: var(--el-font-family-mono, monospace);
  font-size: 12px;
}
</style>
