<template>
  <div>
    <el-row :gutter="16">
      <el-col v-for="m in metrics" :key="m.label" :span="6">
        <MetricCard v-bind="m" />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="16">
        <el-card shadow="never">
          <template #header>近 24 小时功率曲线 (kW)</template>
          <TrendChart :option="lineOption" height="360px" />
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>峰平谷电量构成 (kWh)</template>
          <TrendChart :option="pieOption" height="360px" />
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import MetricCard from '@/components/MetricCard.vue'
import TrendChart from '@/components/TrendChart.vue'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import type { PieItem, PowerCurve } from '@/api/revenue'

const overview = ref({
  todayRevenue: 0,
  transformerLoadPct: 0,
  soc: 0,
  todayChargeKwh: 0
})

const powerCurve = ref<PowerCurve>({
  hours: Array.from({ length: 24 }, (_, i) => `${String(i).padStart(2, '0')}:00`),
  load: [
    120, 110, 100, 95, 98, 110, 150, 220, 280, 320, 340, 360, 350, 330, 310, 300, 320, 360, 380,
    340, 280, 220, 180, 150
  ],
  pv: [0, 0, 0, 0, 0, 10, 40, 90, 150, 200, 240, 260, 270, 250, 220, 180, 120, 60, 10, 0, 0, 0, 0, 0],
  grid: [
    120, 110, 100, 95, 98, 100, 110, 130, 130, 120, 100, 100, 80, 80, 90, 120, 180, 300, 370, 340,
    280, 220, 180, 150
  ]
})

const composition = ref<PieItem[]>([
  { name: '峰段', value: 1200 },
  { name: '平段', value: 1800 },
  { name: '谷段', value: 900 }
])

onMounted(async () => {
  try {
    overview.value = await getOverview()
  } catch {
    /* use mock */
  }
  try {
    const pc = await getPowerCurve()
    if (pc?.hours?.length) powerCurve.value = pc
  } catch {
    /* use mock */
  }
  try {
    const ec = await getEnergyComposition()
    if (ec?.length) composition.value = ec
  } catch {
    /* use mock */
  }
})

const metrics = computed(() => [
  { label: '今日收益', value: overview.value.todayRevenue.toFixed(2), prefix: '¥' },
  { label: '变压器负荷', value: overview.value.transformerLoadPct.toFixed(2), suffix: '%' },
  { label: '储能 SOC', value: overview.value.soc.toFixed(2), suffix: '%' },
  { label: '今日充电量', value: overview.value.todayChargeKwh.toFixed(2), suffix: 'kWh' }
])

const lineOption = computed(() => ({
  tooltip: { trigger: 'axis' as const },
  legend: { data: ['负荷', '光伏', '电网'] },
  grid: { left: 40, right: 20, top: 30, bottom: 30 },
  xAxis: { type: 'category' as const, data: powerCurve.value.hours },
  yAxis: { type: 'value' as const, name: 'kW' },
  series: [
    {
      name: '负荷',
      type: 'line' as const,
      smooth: true,
      data: powerCurve.value.load,
      areaStyle: { opacity: 0.15 }
    },
    { name: '光伏', type: 'line' as const, smooth: true, data: powerCurve.value.pv },
    { name: '电网', type: 'line' as const, smooth: true, data: powerCurve.value.grid }
  ]
}))

const pieOption = computed(() => ({
  tooltip: { trigger: 'item' as const, formatter: '{b}: {c} kWh ({d}%)' },
  legend: { bottom: 0 },
  series: [
    {
      type: 'pie' as const,
      radius: ['40%', '65%'],
      label: { formatter: '{b}\n{d}%' },
      data: composition.value
    }
  ]
}))
</script>
