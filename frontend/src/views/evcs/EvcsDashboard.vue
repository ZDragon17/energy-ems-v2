<template>
  <PageContainer>
    <template #title>光储充概览</template>
    <template #description>充电站 KPI 与功率曲线 · 数据每 60 秒自动刷新</template>

    <el-row :gutter="16">
      <el-col v-for="m in metricCards" :key="m.label" :span="6">
        <StatCard v-bind="m">
          <!-- 口径副标注：利用率=有充电功率的小时占比；营收/充电量按最新数据日（非自然日） -->
          <template v-if="m.label === '桩利用率'" #extra>有充电功率的小时占比</template>
          <template v-else-if="m.label === '今日充电收益' || m.label === '今日充电量'" #extra>{{ dayLabel }}</template>
        </StatCard>
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="16">
        <ChartCard title="近 24 小时充电功率曲线" subtitle="kW" :loading="overview.loading.value" :error="overview.error.value" :empty="chargeAllZero" :option="lineOption" height="340px" @retry="overview.reload">
          <template #empty>
            <el-empty :image-size="72" description="当前没有充电负载——桩空闲或今日尚无充电会话" />
          </template>
        </ChartCard>
      </el-col>
      <el-col :span="8">
        <ChartCard title="收入构成" subtitle="元" :loading="overview.loading.value" :error="overview.error.value" :empty="revenueEmpty" :option="pieOption" height="340px" @retry="overview.reload">
          <template #empty>
            <el-empty :image-size="72" description="最新数据日暂无充电收入（无充电会话或定价未配置）" />
          </template>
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
import { usePageData, usePolling } from '@/composables/usePageData'
import { lineChartBase, pieChartBase } from '@/utils/chartTheme'
import { fmtMoney, fmtNum, fmtPct } from '@/utils/format'
import request from '@/api/request'

interface EvcsOverview {
  todayRevenue: number
  todayChargeKwh: number
  chargerUtilPct: number
  storageSoc: number
  hours: string[]
  chargePower: number[]
  items: { name: string; value: number }[]
  /** 数据日期（YYYY-MM-DD），后端灰度中，旧响应缺失 */
  dataDate?: string
}

const overview = usePageData<EvcsOverview>(() =>
  request.get<unknown, EvcsOverview>('/dashboard/evcs-overview')
)

usePolling(() => void overview.reload(), 60_000)

// dataDate 存在时副标注展示精确数据日期，缺失时兜底"按最新数据日统计"
const dayLabel = computed(() => {
  const d = overview.data.value?.dataDate
  return d ? `数据日期 ${d}` : '按最新数据日统计'
})

const metricCards = computed(() => [
  // 「今日充电收益」而非「今日营收」：首页概览的「今日收益」是站点总收益（账单口径），
  // 本卡是充电收益（遥测口径），金额不同——同名会让用户以为两处数字打架（R21 实测）
  { label: '今日充电收益', value: fmtMoney(overview.data.value?.todayRevenue), prefix: '¥', icon: 'Money', tone: 'success' as const },
  { label: '今日充电量', value: fmtNum(overview.data.value?.todayChargeKwh), suffix: 'kWh', icon: 'Lightning', tone: 'brand' as const },
  { label: '桩利用率', value: fmtPct(overview.data.value?.chargerUtilPct), icon: 'Odometer', tone: 'warning' as const },
  { label: '储能 SOC', value: fmtPct(overview.data.value?.storageSoc), icon: 'Suitcase', tone: 'brand' as const }
])

// 空态语义区分：充电功率全 0 是「当前无充电负载」而非「无数据」——桩在线但没人充电是正常运营态，
// 用「暂无数据」会让用户以为页面坏了（五轮交互实测发现 #4）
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
