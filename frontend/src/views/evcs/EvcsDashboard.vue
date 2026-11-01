<template>
  <PageContainer>
    <template #title>光储充概览</template>
    <template #description>充电站 KPI 与功率曲线 · 数据每 60 秒自动刷新</template>

    <el-row :gutter="16">
      <el-col v-for="m in metricCards" :key="m.label" :span="6">
        <StatCard v-bind="m" />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="16">
        <ChartCard title="近 12 小时充电功率曲线" subtitle="kW" :loading="overview.loading.value" :error="overview.error.value" :empty="chargeAllZero" :option="lineOption" height="340px" @retry="overview.reload" />
      </el-col>
      <el-col :span="8">
        <ChartCard title="收入构成" subtitle="元" :loading="overview.loading.value" :error="overview.error.value" :empty="revenueEmpty" :option="pieOption" height="340px" @retry="overview.reload" />
      </el-col>
    </el-row>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import { usePageData, usePolling } from '@/composables/usePageData'
import { lineChartBase, pieChartBase } from '@/utils/chartTheme'
import { fmtMoney, fmtPct } from '@/utils/format'
import request from '@/api/request'

interface EvcsOverview {
  todayRevenue: number
  todayChargeKwh: number
  chargerUtilPct: number
  storageSoc: number
  hours: string[]
  chargePower: number[]
  items: { name: string; value: number }[]
}

const overview = usePageData<EvcsOverview>(() =>
  request.get<unknown, EvcsOverview>('/dashboard/evcs-overview')
)

usePolling(() => void overview.reload(), 60_000)

const metricCards = computed(() => [
  { label: '今日营收', value: fmtMoney(overview.data.value?.todayRevenue), prefix: '¥', icon: 'Money', tone: 'success' as const },
  { label: '今日充电量', value: overview.data.value?.todayChargeKwh ?? '--', suffix: 'kWh', icon: 'Lightning', tone: 'brand' as const },
  { label: '桩利用率', value: fmtPct(overview.data.value?.chargerUtilPct), icon: 'Odometer', tone: 'warning' as const },
  { label: '储能 SOC', value: fmtPct(overview.data.value?.storageSoc), icon: 'Battery', tone: 'brand' as const }
])

const chargeAllZero = computed(() => !(overview.data.value?.chargePower ?? []).some((v) => v !== 0))
const revenueEmpty = computed(() => !(overview.data.value?.items ?? []).some((d) => d.value > 0))

const lineOption = computed(() =>
  lineChartBase(
    overview.data.value?.hours ?? [],
    [
      {
        name: '充电功率',
        type: 'line',
        smooth: true,
        symbol: 'none',
        data: overview.data.value?.chargePower ?? [],
        areaStyle: { opacity: 0.15 }
      }
    ]
  )
)

const pieOption = computed(() => pieChartBase(overview.data.value?.items ?? [], ' 元'))
</script>
