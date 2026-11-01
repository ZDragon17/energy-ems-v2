<template>
  <div ref="chartRef" class="trend-chart" :style="{ height }"></div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch, type PropType } from 'vue'
import type { EChartsOption } from 'echarts'
import echarts from '@/utils/echarts'

const props = defineProps({
  option: { type: Object as PropType<EChartsOption>, required: true },
  height: { type: String, default: '320px' }
})

const chartRef = ref<HTMLDivElement>()
let chart: echarts.ECharts | null = null

function render() {
  if (!chartRef.value) return
  if (!chart) chart = echarts.init(chartRef.value)
  chart.setOption(props.option, true)
}

function resize() {
  chart?.resize()
}

onMounted(() => {
  render()
  window.addEventListener('resize', resize)
  // 主题切换时重渲染：series/轴色取自 CSS 变量，切主题后需重取
  window.addEventListener('theme-change', render)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', resize)
  window.removeEventListener('theme-change', render)
  chart?.dispose()
  chart = null
})

watch(
  () => props.option,
  () => render(),
  { deep: true }
)
</script>

<style scoped>
.trend-chart {
  width: 100%;
}
</style>
