<template>
  <PageContainer>
    <template #title>{{ tenantName ? `${tenantName} · 站点总览` : '首页概览' }}</template>
    <template #description>
      {{ tenantName ? '平台抽查 · 查看该租户站点运行情况' : '站点运行总览 · 数据每 60 秒自动刷新' }}
      <el-button v-if="tenantName" text type="primary" size="small" style="margin-left: 8px" @click="$router.push('/platform')">返回平台概览</el-button>
    </template>

    <!-- KPI 行 -->
    <el-row :gutter="16" style="margin-bottom: 16px">
      <el-col :span="24">
        <el-card shadow="never" class="next-card">
          <div class="next-row">
            <span class="next-label">下一步</span>
            <el-button link type="primary" @click="$router.push('/asset/sites')">查看站点</el-button>
            <el-button link type="primary" @click="$router.push('/asset/devices')">查看设备</el-button>
            <el-button link type="primary" @click="$router.push('/alert/center')">处理告警</el-button>
            <el-button link type="primary" @click="$router.push('/billing/monthly')">账单与月结</el-button>
          </div>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16">
      <el-col v-for="m in metricCards" :key="m.label" :span="6">
        <!-- 今日收益/充电量按最新数据日统计，后端返回 dataDate 时副标注展示 -->
        <StatCard v-bind="m" :loading="overview.loading.value" :style="{ cursor: m.to ? 'pointer' : undefined }"
          @click="m.to ? $router.push(m.to) : undefined">
          <template v-if="dateExtra && (m.label === '今日收益' || m.label === '今日充电量')" #extra>{{ dateExtra }}</template>
        </StatCard>
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="16">
        <ChartCard
          title="近 24 小时功率曲线"
          subtitle="kW · 滚动窗口，停报时回退最近数据日"
          :loading="curve.loading.value"
          :error="curve.error.value"
          :empty="curveAllZero"
          :option="lineOption"
          height="340px"
          @retry="curve.reload"
        />
      </el-col>
      <el-col :span="8">
        <ChartCard
          title="峰平谷电量构成"
          subtitle="kWh"
          :loading="composition.loading.value"
          :error="composition.error.value"
          :empty="compositionEmpty"
          :option="pieOption"
          height="340px"
          @retry="composition.reload"
        />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="24">
        <ChartCard
          title="最近告警"
          subtitle="仅展示未恢复告警"
          :loading="alerts.loading.value"
          :error="alerts.error.value"
          :empty="recentAlerts.length === 0"
          :option="{}"
          @retry="alerts.reload"
        >
          <template #empty>
            <el-empty description="暂无未恢复告警，一切正常" />
          </template>
          <template #extra>
            <el-button text type="primary" @click="$router.push('/alert/center')">全部告警</el-button>
          </template>
          <el-table :data="recentAlerts" size="large" :show-header="true" :row-class-name="alertRowClass">
            <el-table-column label="级别" width="90">
              <template #default="{ row }">
                <StatusTag :value="row.level" />
              </template>
            </el-table-column>
            <el-table-column prop="message" label="内容" min-width="320" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <StatusTag :value="row.status" />
              </template>
            </el-table-column>
            <el-table-column label="时间" width="140">
              <template #default="{ row }">{{ fmtTime(row.occurTime) }}</template>
            </el-table-column>
          </el-table>
        </ChartCard>
      </el-col>
    </el-row>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute } from 'vue-router'
import PageContainer from '@/components/PageContainer.vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusTag from '@/components/StatusTag.vue'
import { usePageData, usePolling } from '@/composables/usePageData'
import { lineChartBase, pieChartBase, chartAxisLabel, chartSecondaryLabel } from '@/utils/chartTheme'
import { fmtMoney, fmtNum, fmtPct, fmtTime } from '@/utils/format'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import { listAlerts } from '@/api/alert'
import type { PowerCurve, PieItem } from '@/api/revenue'
import type { AlertItem } from '@/api/alert'

const route = useRoute()

/** 平台概览下钻：带 tenantId 时显示该租户站点（超管抽查），否则按本租户站点 */
const tenantId = computed(() => (route.query.tenantId as string) || undefined)
const tenantName = computed(() => (route.query.tenantName as string) || undefined)

/** 60s 轮询（页面隐藏自动暂停），替代旧版一次性加载 */
const overview = usePageData(() => getOverview({ tenantId: tenantId.value }))
const curve = usePageData<PowerCurve>(() => getPowerCurve({ tenantId: tenantId.value }))
const composition = usePageData<PieItem[]>(() => getEnergyComposition({ tenantId: tenantId.value }))
const alerts = usePageData<AlertItem[]>(async () => {
  // 副标题"仅展示未恢复告警"：查询即过滤 active，避免已确认记录混入
  const res = await listAlerts({ page: 1, pageSize: 5, status: 'active', tenantId: tenantId.value })
  return (res.records ?? res.list ?? []) as AlertItem[]
})

usePolling(() => {
  void overview.reload()
  void curve.reload()
}, 60_000)

// keep-alive 缓存场景：平台概览 → 不同租户行反复下钻同一页面实例，租户变化须重载
watch(tenantId, () => {
  void overview.reload()
  void curve.reload()
  void composition.reload()
  void alerts.reload()
})

// 后端正在加 dataDate（数据日期），返回缺失时副标注不渲染，保持现状
const dateExtra = computed(() => {
  const d = overview.data.value?.dataDate
  return d ? `数据日期 ${d}` : undefined
})

const metricCards = computed(() => [
  {
    label: '今日收益',
    value: fmtMoney(overview.data.value?.todayRevenue),
    prefix: '¥',
    icon: 'Coin',
    tone: 'success' as const,
    to: '/revenue/report'
  },
  {
    label: '变压器负荷',
    value: fmtPct(overview.data.value?.transformerLoadPct),
    icon: 'Odometer',
    tone: 'brand' as const,
    to: '/energy/analysis'
  },
  {
    label: '储能 SOC',
    value: fmtPct(overview.data.value?.soc),
    icon: 'Suitcase',
    tone: 'warning' as const,
    to: '/strategy/energy-storage'
  },
  {
    label: '今日充电量',
    value: fmtNum(overview.data.value?.todayChargeKwh),
    suffix: 'kWh',
    icon: 'Lightning',
    tone: 'brand' as const
  }
])

const recentAlerts = computed(() => alerts.data.value ?? [])

/** 告警行背景色：urgent 红底、important 橙底，直观区分级别 */
function alertRowClass({ row }: { row: AlertItem }): string {
  if (row.level === 'urgent') return 'alert-row-urgent'
  if (row.level === 'important') return 'alert-row-important'
  return ''
}

const curveAllZero = computed(() => {
  const pc = curve.data.value
  if (!pc?.hours?.length) return true
  return !pc.load.some((v) => v !== 0) && !pc.pv.some((v) => v !== 0) && !pc.grid.some((v) => v !== 0)
})

const compositionEmpty = computed(
  () => !(composition.data.value ?? []).some((d) => d.value > 0)
)

const lineOption = computed(() => {
  const load = curve.data.value?.load ?? []
  const maxVal = Math.max(...load, 0)
  return lineChartBase(curve.data.value?.hours ?? [], [
    {
      name: '负荷',
      type: 'line',
      smooth: true,
      symbol: 'none',
      data: load,
      areaStyle: { opacity: 0.12 },
      markPoint: maxVal > 0
        ? { data: [{ type: 'max', name: '峰值' }], symbolSize: 44, itemStyle: { color: '#ef4444' } }
        : undefined
    },
    { name: '光伏', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.pv ?? [] },
    { name: '电网', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.grid ?? [] }
  ])
})

const totalKwh = computed(() => {
  const items = composition.data.value ?? []
  return items.reduce((sum, d) => sum + (d.value || 0), 0)
})

const pieOption = computed(() => {
  const base = pieChartBase(composition.data.value ?? [], ' kWh')
  const items = composition.data.value ?? []
  const centerText = items.some((d) => d.value > 0)
    ? totalKwh.value.toLocaleString('zh-CN', { maximumFractionDigits: 0 })
    : ''
  return {
    ...base,
    title: centerText
      ? {
          text: centerText,
          subtext: '总电量 kWh',
          left: 'center',
          top: '36%',
          textStyle: { fontSize: 20, fontWeight: 700, color: chartAxisLabel() },
          subtextStyle: { fontSize: 11, color: chartSecondaryLabel() }
        }
      : undefined
  }
})
</script>

<style scoped>
/* 告警行级别底色（Element Plus 官方口径：覆盖行级 tr 背景 token） */
:deep(.alert-row-urgent) {
  --el-table-tr-bg-color: var(--el-color-danger-light-9);
}
:deep(.alert-row-important) {
  --el-table-tr-bg-color: var(--el-color-warning-light-9);
}
.next-card { padding: 12px 16px; }
.next-row { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; }
.next-label { font-size: 12px; color: var(--text-muted); }
</style>
