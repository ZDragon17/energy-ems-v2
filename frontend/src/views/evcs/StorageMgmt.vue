<template>
  <PageContainer>
    <template #title>储能管理</template>
    <template #description>光储充一体站的 SOC 监视与充放电计划</template>

    <el-row :gutter="16">
      <el-col :span="10">
        <ChartCard title="储能 SOC" :loading="storage.loading.value" :error="storage.error.value" :option="gaugeOption" height="300px" @retry="storage.reload" />
      </el-col>
      <el-col :span="14">
        <ChartCard title="今日充放电计划" subtitle="kW" :loading="storage.loading.value" :error="storage.error.value" :empty="planEmpty" :option="planOption" height="300px" @retry="storage.reload" />
      </el-col>
    </el-row>

    <div style="margin-top: 16px">
      <StrategyPanel />
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import StrategyPanel from '@/components/StrategyPanel.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase } from '@/utils/chartTheme'
import request from '@/api/request'

interface StorageData {
  soc: number
  plan: { period: string; chargeKw: number; dischargeKw: number }[]
}

const storage = usePageData<StorageData>(() =>
  request.get<unknown, StorageData>('/dashboard/evcs-storage')
)

const planEmpty = computed(() => {
  const plan = storage.data.value?.plan ?? []
  return !plan.some((p) => p.chargeKw !== 0 || p.dischargeKw !== 0)
})

const gaugeOption = computed(() => ({
  series: [
    {
      type: 'gauge' as const,
      startAngle: 210,
      endAngle: -30,
      min: 0,
      max: 100,
      radius: '95%',
      axisTick: { show: false },
      splitLine: { show: false },
      axisLabel: { show: false },
      progress: { show: true, width: 12 },
      detail: { formatter: '{value}%', fontSize: 26, color: 'inherit' },
      data: [{ value: Number((storage.data.value?.soc ?? 0).toFixed(2)), name: 'SOC' }]
    }
  ]
}))

const planOption = computed(() =>
  barChartBase(
    (storage.data.value?.plan ?? []).map((p) => p.period),
    (storage.data.value?.plan ?? []).map((p) => p.chargeKw - p.dischargeKw),
    { name: '净功率', unit: ' kW' }
  )
)
</script>
