<template>
  <el-card shadow="never">
    <template #header>
      各车间用电排名
      <el-tag style="margin-left: 8px" type="warning" size="small">演示数据</el-tag>
    </template>
    <TrendChart :option="barOption" height="420px" />
  </el-card>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import TrendChart from '@/components/TrendChart.vue'

const data = [
  { workshop: '一车间', value: 4200 },
  { workshop: '二车间', value: 3800 },
  { workshop: '三车间', value: 3100 },
  { workshop: '四车间', value: 2600 },
  { workshop: '五车间', value: 1900 }
]

const barOption = computed(() => ({
  tooltip: { trigger: 'axis', formatter: '{b}: {c} kWh' },
  grid: { left: 60, right: 30, top: 30, bottom: 40 },
  xAxis: { type: 'category', data: data.map((d) => d.workshop) },
  yAxis: { type: 'value', name: 'kWh' },
  series: [
    {
      type: 'bar',
      data: data.map((d) => d.value),
      itemStyle: { color: '#409eff' },
      barWidth: 36,
      label: { show: true, position: 'top' }
    }
  ]
}))
</script>
