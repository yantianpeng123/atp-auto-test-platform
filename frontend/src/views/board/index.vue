<template>
  <div class="board">
    <!-- 顶部筛选条 -->
    <el-card shadow="never" class="filter-card">
      <div class="filter-row">
        <span class="filter-label">统计范围</span>
        <el-select v-model="range" style="width: 128px" @change="loadAll">
          <el-option label="近 7 天" value="7d" />
          <el-option label="近 30 天" value="30d" />
          <el-option label="近 90 天" value="90d" />
        </el-select>
        <el-select
          v-model="envId"
          clearable
          placeholder="全部环境"
          style="width: 180px"
          @change="loadAll"
        >
          <el-option v-for="e in envs" :key="e.id" :label="e.name" :value="e.id" />
        </el-select>
        <el-button :icon="Refresh" :loading="loading" @click="loadAll">刷新</el-button>
        <span class="filter-hint">数据实时聚合自执行记录，最多回溯 90 天</span>
      </div>
    </el-card>

    <!-- KPI -->
    <div class="kpi-grid">
      <el-card v-for="k in kpis" :key="k.label" shadow="never" class="kpi-card">
        <div class="kpi-label">{{ k.label }}</div>
        <div class="kpi-value" :style="{ color: k.color }">
          {{ k.value }}<span v-if="k.suffix" class="kpi-suffix">{{ k.suffix }}</span>
        </div>
      </el-card>
    </div>

    <!-- 图表区 -->
    <div class="chart-grid">
      <el-card shadow="never">
        <template #header>
          <div class="card-head"><span class="card-title">执行趋势</span></div>
        </template>
        <div ref="trendEl" v-loading="loading" class="chart" />
      </el-card>

      <el-card shadow="never">
        <template #header>
          <div class="card-head">
            <span class="card-title">执行分布</span>
            <el-radio-group v-model="dim" size="small" @change="loadDistribution">
              <el-radio-button value="env">按环境</el-radio-button>
              <el-radio-button value="plan">按计划</el-radio-button>
              <el-radio-button value="module">按模块</el-radio-button>
            </el-radio-group>
          </div>
        </template>
        <div ref="distEl" v-loading="distLoading" class="chart" />
      </el-card>
    </div>

    <!-- 表格区 -->
    <div class="table-grid">
      <el-card shadow="never">
        <template #header>
          <div class="card-head"><span class="card-title">失败次数最多的用例</span></div>
        </template>
        <el-table :data="topFailed" size="small" height="288" empty-text="所选范围内没有失败用例">
          <el-table-column type="index" label="#" width="52" />
          <el-table-column prop="caseName" label="用例" min-width="150" show-overflow-tooltip />
          <el-table-column prop="failCount" label="失败次数" width="100" align="right">
            <template #default="{ row }">
              <span class="fail-num">{{ row.failCount }}</span>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never">
        <template #header>
          <div class="card-head">
            <span class="card-title">最近执行</span>
            <span class="card-hint">点击行查看报告</span>
          </div>
        </template>
        <el-table
          :data="recentList"
          size="small"
          height="288"
          empty-text="暂无执行记录"
          @row-click="goReport"
        >
          <el-table-column prop="caseName" label="用例" min-width="130" show-overflow-tooltip />
          <el-table-column prop="status" label="结果" width="88">
            <template #default="{ row }">
              <el-tag :type="statusTag(row.status)" size="small" effect="plain">
                {{ statusText(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="startTime" label="开始时间" width="152" />
          <el-table-column label="耗时" width="88" align="right">
            <template #default="{ row }">{{ durationText(row.durationMs) }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import {
  GridComponent,
  LegendComponent,
  TitleComponent,
  TooltipComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { EChartsOption } from 'echarts'
import { useProjectStore } from '@/stores/project'
import { getEnvList } from '@/api/env'
import {
  getBoardDistribution,
  getBoardRecent,
  getBoardSummary,
  getBoardTopFailed,
  getBoardTrend
} from '@/api/dashboard'
import type {
  BoardQuery,
  DashboardDistribution,
  DashboardRecent,
  DashboardSummary,
  DashboardTopFailed,
  DashboardTrend,
  EnvInfo
} from '@/api/types'

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  LegendComponent,
  TitleComponent,
  TooltipComponent,
  CanvasRenderer
])

type ChartInstance = ReturnType<typeof echarts.init>

const router = useRouter()
const projectStore = useProjectStore()

const range = ref('30d')
const dim = ref<string>('env')
const envId = ref<number | undefined>(undefined)
const envs = ref<EnvInfo[]>([])
const loading = ref(false)
const distLoading = ref(false)

const summaryData = ref<DashboardSummary>({
  caseCount: 0,
  execCount: 0,
  passRate: 0,
  failRate: 0,
  avgDurationMs: 0
})
const topFailed = ref<DashboardTopFailed[]>([])
const recentList = ref<DashboardRecent[]>([])

const trendEl = ref<HTMLElement | null>(null)
const distEl = ref<HTMLElement | null>(null)
let trendChart: ChartInstance | null = null
let distChart: ChartInstance | null = null

const kpis = computed(() => [
  { label: '用例总数', value: String(summaryData.value.caseCount), suffix: '', color: '#1d63d1' },
  { label: '执行次数', value: String(summaryData.value.execCount), suffix: '', color: '#0f2444' },
  {
    label: '通过率',
    value: summaryData.value.passRate.toFixed(1),
    suffix: '%',
    color: '#0f9d6a'
  },
  {
    label: '失败率',
    value: summaryData.value.failRate.toFixed(1),
    suffix: '%',
    color: '#e05252'
  },
  {
    label: '平均耗时',
    value: durationText(summaryData.value.avgDurationMs),
    suffix: '',
    color: '#854f0b'
  }
])

function envIdValue(): number | undefined {
  return typeof envId.value === 'number' ? envId.value : undefined
}

function query(): BoardQuery {
  return { range: range.value, envId: envIdValue(), limit: 10 }
}

function durationText(ms: number): string {
  if (!ms || ms < 0) return '0s'
  if (ms < 1000) return `${ms}ms`
  if (ms < 60000) return `${(ms / 1000).toFixed(1)}s`
  return `${(ms / 60000).toFixed(1)}min`
}

function statusText(s: string): string {
  return s === 'SUCCESS' ? '通过' : s === 'FAILED' ? '失败' : '进行中'
}

function statusTag(s: string): 'success' | 'danger' | 'primary' {
  return s === 'SUCCESS' ? 'success' : s === 'FAILED' ? 'danger' : 'primary'
}

function goReport(row: DashboardRecent) {
  if (row?.executionId) router.push(`/execution/${row.executionId}`)
}

/** 后端只返回有执行记录的日期，前端补齐区间内的空日期，折线才连续 */
function fillTrend(rows: DashboardTrend[]): DashboardTrend[] {
  const days = Number.parseInt(range.value, 10) || 30
  const byDate = new Map(rows.map((r) => [r.date, r]))
  const out: DashboardTrend[] = []
  const today = new Date()
  for (let i = days - 1; i >= 0; i--) {
    const d = new Date(today)
    d.setDate(today.getDate() - i)
    const key = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(
      d.getDate()
    ).padStart(2, '0')}`
    out.push(byDate.get(key) ?? { date: key, execCount: 0, passRate: 0 })
  }
  return out
}

const emptyTitle = {
  text: '所选范围内暂无执行数据',
  left: 'center',
  top: 'middle',
  textStyle: { color: '#9ca3af', fontSize: 13, fontWeight: 'normal' as const }
}

function ensureChart(el: HTMLElement | null, current: ChartInstance | null): ChartInstance | null {
  if (!el) return current
  if (current && !current.isDisposed()) return current
  return echarts.init(el)
}

function renderTrend(rows: DashboardTrend[]) {
  if (!trendChart) return
  const days = Number.parseInt(range.value, 10) || 30
  const option: EChartsOption = {
    color: ['#1d63d1', '#0f9d6a'],
    title: rows.some((r) => r.execCount > 0) ? undefined : emptyTitle,
    tooltip: { trigger: 'axis' },
    legend: { data: ['执行次数', '通过率'], bottom: 0, textStyle: { color: '#6b7280' } },
    grid: { left: 48, right: 56, top: 28, bottom: 48 },
    xAxis: {
      type: 'category',
      data: rows.map((r) => r.date.slice(5)),
      axisLabel: { color: '#6b7280', rotate: days > 30 ? 45 : 0 },
      axisTick: { show: false }
    },
    yAxis: [
      {
        type: 'value',
        name: '次数',
        minInterval: 1,
        splitLine: { lineStyle: { color: '#f0f1f3' } }
      },
      {
        type: 'value',
        name: '通过率',
        min: 0,
        max: 100,
        axisLabel: { formatter: '{value}%' },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        name: '执行次数',
        type: 'bar',
        data: rows.map((r) => r.execCount),
        barMaxWidth: 22,
        itemStyle: { color: '#1d63d1', borderRadius: [3, 3, 0, 0] }
      },
      {
        name: '通过率',
        type: 'line',
        yAxisIndex: 1,
        data: rows.map((r) => r.passRate),
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: { width: 2, color: '#0f9d6a' },
        itemStyle: { color: '#0f9d6a' }
      }
    ]
  }
  trendChart.setOption(option, true)
}

function renderDist(rows: DashboardDistribution[]) {
  if (!distChart) return
  const option: EChartsOption = {
    color: ['#1d63d1', '#0f9d6a', '#f0a020', '#8b5cf6', '#e05252', '#0ea5e9', '#64748b', '#d946a0'],
    title: rows.length ? undefined : emptyTitle,
    tooltip: { trigger: 'item', formatter: '{b}: {c} ({d}%)' },
    legend: {
      type: 'scroll',
      orient: 'vertical',
      right: 6,
      top: 'middle',
      textStyle: { color: '#6b7280' }
    },
    series: [
      {
        name: '执行分布',
        type: 'pie',
        radius: ['42%', '68%'],
        center: ['36%', '52%'],
        avoidLabelOverlap: true,
        data: rows.map((r) => ({ name: r.name, value: r.value })),
        label: { formatter: '{b}\n{c}', color: '#4b5563' },
        itemStyle: { borderColor: '#ffffff', borderWidth: 2 }
      }
    ]
  }
  distChart.setOption(option, true)
}

async function loadEnvs() {
  const pid = projectStore.currentProject?.id
  if (!pid) return
  try {
    const page = await getEnvList({ projectId: pid, page: 1, size: 200 })
    envs.value = page.records ?? []
  } catch {
    envs.value = []
  }
}

async function loadDistribution() {
  distLoading.value = true
  try {
    const rows = await getBoardDistribution({
      ...query(),
      dim: dim.value as BoardQuery['dim']
    })
    renderDist(rows ?? [])
  } catch {
    /* 接口层已提示 */
  } finally {
    distLoading.value = false
  }
}

async function loadAll() {
  loading.value = true
  const q = query()
  // 分项兜底：某个聚合失败不拖垮整页，其余卡片照常展示
  const [s, t, d, f, r] = await Promise.allSettled([
    getBoardSummary(q),
    getBoardTrend(q),
    getBoardDistribution({ ...q, dim: dim.value as BoardQuery['dim'] }),
    getBoardTopFailed(q),
    getBoardRecent(q)
  ])
  if (s.status === 'fulfilled') summaryData.value = s.value
  if (t.status === 'fulfilled') renderTrend(fillTrend(t.value ?? []))
  if (d.status === 'fulfilled') renderDist(d.value ?? [])
  if (f.status === 'fulfilled') topFailed.value = f.value ?? []
  if (r.status === 'fulfilled') recentList.value = r.value ?? []
  loading.value = false
}

function handleResize() {
  trendChart?.resize()
  distChart?.resize()
}

onMounted(async () => {
  await nextTick()
  trendChart = ensureChart(trendEl.value, trendChart)
  distChart = ensureChart(distEl.value, distChart)
  window.addEventListener('resize', handleResize)
  await Promise.all([loadEnvs(), loadAll()])
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  distChart?.dispose()
  trendChart = null
  distChart = null
})
</script>

<style scoped>
.board {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.filter-card :deep(.el-card__body) {
  padding: 14px 18px;
}

.filter-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.filter-label {
  font-size: 14px;
  font-weight: 500;
  color: #1f2937;
}

.filter-hint {
  margin-left: auto;
  font-size: 12px;
  color: #9ca3af;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 16px;
}

.kpi-card :deep(.el-card__body) {
  padding: 18px 20px;
}

.kpi-label {
  font-size: 13px;
  color: #6b7280;
}

.kpi-value {
  margin-top: 8px;
  font-size: 26px;
  font-weight: 600;
  line-height: 1.2;
}

.kpi-suffix {
  margin-left: 2px;
  font-size: 15px;
  font-weight: 500;
}

.chart-grid,
.table-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
  align-items: start;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 500;
  color: #1f2937;
}

.card-hint {
  font-size: 12px;
  color: #9ca3af;
}

.chart {
  width: 100%;
  height: 300px;
}

.fail-num {
  font-weight: 600;
  color: #e05252;
}

:deep(.el-table__row) {
  cursor: pointer;
}

@media (max-width: 1280px) {
  .kpi-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 1100px) {
  .chart-grid,
  .table-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .kpi-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .filter-hint {
    display: none;
  }
}
</style>
