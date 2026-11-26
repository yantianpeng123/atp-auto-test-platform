<template>
  <el-table
    :data="rows"
    size="small"
    border
    :empty-text="'无断言'"
    :row-class-name="rowClassName"
    class="assertion-result-table"
    :class="{ 'is-compact': compact }"
  >
    <el-table-column label="结果" width="70" align="center">
      <template #default="{ row }">
        <el-tag :type="row.passed ? 'success' : 'danger'" size="small" effect="plain">
          {{ row.passed ? '通过' : '失败' }}
        </el-tag>
      </template>
    </el-table-column>

    <el-table-column label="断言" min-width="170" show-overflow-tooltip>
      <template #default="{ row }">{{ titleOf(row) }}</template>
    </el-table-column>

    <el-table-column v-if="!compact" label="操作符" width="90">
      <template #default="{ row }">{{ operatorLabel(row.operator) }}</template>
    </el-table-column>

    <el-table-column label="期望" min-width="120" show-overflow-tooltip>
      <template #default="{ row }">
        <span class="cell-text">{{ display(row.expected) }}</span>
      </template>
    </el-table-column>

    <el-table-column label="实际" min-width="120" show-overflow-tooltip>
      <template #default="{ row }">
        <span class="cell-text">{{ display(row.actual) }}</span>
      </template>
    </el-table-column>

    <el-table-column v-if="!compact" label="说明" min-width="200" show-overflow-tooltip>
      <template #default="{ row }">{{ row.message || '-' }}</template>
    </el-table-column>
  </el-table>
</template>

<script setup lang="ts">
import type { AssertionResultItem } from '@/api/types'
import { operatorLabel, typeLabel } from '@/utils/assertion'

withDefaults(defineProps<{
  rows: AssertionResultItem[]
  /** 调试抽屉等窄容器用紧凑模式：隐藏操作符与说明列 */
  compact?: boolean
}>(), {
  compact: false
})

/** label 优先，其次「中文类型 + 路径」，兼容历史数据（label 为 null） */
function titleOf(row: AssertionResultItem): string {
  const label = row.label?.trim()
  if (label) return label
  const base = typeLabel(row.type)
  return row.path?.trim() ? `${base} ${row.path.trim()}` : base
}

function display(value: string | null | undefined): string {
  if (value === null || value === undefined) return '<空>'
  return value === '' ? '<空串>' : value
}

function rowClassName({ row }: { row: AssertionResultItem }): string {
  return row.passed ? '' : 'row-failed'
}
</script>

<style scoped>
.assertion-result-table {
  width: 100%;
}

.assertion-result-table :deep(.row-failed) td {
  background: var(--el-color-danger-light-9);
}

.cell-text {
  font-family: var(--el-font-family-mono, monospace);
  font-size: 12px;
  word-break: break-all;
}

.assertion-result-table.is-compact :deep(.el-table__cell) {
  padding: 4px 0;
}
</style>
