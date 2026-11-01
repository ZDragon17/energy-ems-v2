<template>
  <PageContainer>
    <template #title>首页概览</template>
    <template #description>站点运行总览 · 数据每 60 秒自动刷新</template>

    <!-- KPI 行 -->
    <el-row :gutter="16">
      <el-col v-for="m in metricCards" :key="m.label" :span="6">
        <!-- 今日收益/充电量按最新数据日统计，后端返回 dataDate 时副标注展示 -->
        <StatCard v-bind="m">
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
          <template #extra>
            <el-button text type="primary" @click="$router.push('/alert/center')">全部告警</el-button>
          </template>
          <el-table :data="recentAlerts" size="large" :show-header="true">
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
import { computed } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusTag from '@/components/StatusTag.vue'
import { usePageData, usePolling } from '@/composables/usePageData'
import { lineChartBase, pieChartBase } from '@/utils/chartTheme'
import { fmtMoney, fmtNum, fmtPct, fmtTime } from '@/utils/format'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import { listAlerts } from '@/api/alert'
import type { PowerCurve, PieItem } from '@/api/revenue'
import type { AlertItem } from '@/api/alert'

/** 60s 轮询（页面隐藏自动暂停），替代旧版一次性加载 */
const overview = usePageData(() => getOverview())
const curve = usePageData<PowerCurve>(() => getPowerCurve())
const composition = usePageData<PieItem[]>(() => getEnergyComposition())
const alerts = usePageData<AlertItem[]>(async () => {
  // 副标题"仅展示未恢复告警"：查询即过滤 active，避免已确认记录混入
  const res = await listAlerts({ page: 1, pageSize: 5, status: 'active' })
  return (res.records ?? res.list ?? []) as AlertItem[]
})

usePolling(() => {
  void overview.reload()
  void curve.reload()
}, 60_000)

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
    tone: 'success' as const
  },
  {
    label: '变压器负荷',
    value: fmtPct(overview.data.value?.transformerLoadPct),
    icon: 'Odometer',
    tone: 'brand' as const
  },
  {
    label: '储能 SOC',
    value: fmtPct(overview.data.value?.soc),
    icon: 'Suitcase',
    tone: 'warning' as const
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

const curveAllZero = computed(() => {
  const pc = curve.data.value
  if (!pc?.hours?.length) return true
  return !pc.load.some((v) => v !== 0) && !pc.pv.some((v) => v !== 0) && !pc.grid.some((v) => v !== 0)
})

const compositionEmpty = computed(
  () => !(composition.data.value ?? []).some((d) => d.value > 0)
)

const lineOption = computed(() =>
  lineChartBase(curve.data.value?.hours ?? [], [
    {
      name: '负荷',
      type: 'line',
      smooth: true,
      symbol: 'none',
      data: curve.data.value?.load ?? [],
      areaStyle: { opacity: 0.12 }
    },
    { name: '光伏', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.pv ?? [] },
    { name: '电网', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.grid ?? [] }
  ])
)

const pieOption = computed(() => pieChartBase(composition.data.value ?? [], ' kWh'))
</script>
