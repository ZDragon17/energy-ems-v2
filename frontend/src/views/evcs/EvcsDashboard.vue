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
          <template #header>近 12 小时充电功率曲线 (kW)</template>
          <TrendChart :option="lineOption" height="360px" />
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>收入构成（元）</template>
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
import request from '@/api/request'

const todayRevenue = ref(0)
const todayChargeKwh = ref(0)
const chargerUtilPct = ref(0)
const storageSoc = ref(0)

const hours = ref(
  Array.from({ length: 12 }, (_, i) => {
    const h = new Date().getHours() - 11 + i
    const hh = ((h + 24) % 24).toString().padStart(2, '0')
    return `${hh}:00`
  })
)
const chargePower = ref<number[]>([
  20, 25, 18, 15, 22, 40, 80, 120, 150, 130, 90, 60
])

const revenuePie = ref([
  { name: '电费', value: 1850.5 },
  { name: '服务费', value: 620.3 }
])

onMounted(async () => {
  try {
    const r = await request.get<unknown, {
      todayRevenue: number
      todayChargeKwh: number
      chargerUtilPct: number
      storageSoc: number
      hours: string[]
      chargePower: number[]
      items: { name: string; value: number }[]
    }>('/evcs/overview')
    if (r) {
      todayRevenue.value = r.todayRevenue ?? 0
      todayChargeKwh.value = r.todayChargeKwh ?? 0
      chargerUtilPct.value = r.chargerUtilPct ?? 0
      storageSoc.value = r.storageSoc ?? 0
      if (r.hours?.length) hours.value = r.hours
      if (r.chargePower?.length) chargePower.value = r.chargePower
      if (r.items?.length) revenuePie.value = r.items
    }
  } catch {
    /* use mock */
  }
})

const metrics = computed(() => [
  { label: '今日营收', value: todayRevenue.value.toFixed(2), prefix: '¥' },
  { label: '今日充电量', value: todayChargeKwh.value.toFixed(2), suffix: 'kWh' },
  { label: '桩利用率', value: chargerUtilPct.value.toFixed(2), suffix: '%' },
  { label: '储能 SOC', value: storageSoc.value.toFixed(2), suffix: '%' }
])

const lineOption = computed(() => ({
  tooltip: { trigger: 'axis' },
  legend: { data: ['充电功率'] },
  grid: { left: 40, right: 20, top: 30, bottom: 30 },
  xAxis: { type: 'category', data: hours.value },
  yAxis: { type: 'value', name: 'kW' },
  series: [
    {
      name: '充电功率',
      type: 'line',
      smooth: true,
      data: chargePower.value,
      areaStyle: { opacity: 0.15 },
      itemStyle: { color: '#409eff' }
    }
  ]
}))

const pieOption = computed(() => ({
  tooltip: { trigger: 'item', formatter: '{b}: ¥{c} ({d}%)' },
  legend: { bottom: 0 },
  series: [
    {
      type: 'pie',
      radius: ['40%', '65%'],
      label: { formatter: '{b}\n{d}%' },
      data: revenuePie.value
    }
  ]
}))
</script>
