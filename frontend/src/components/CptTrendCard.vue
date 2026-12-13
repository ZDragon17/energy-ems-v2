<template>
  <div ref="chartRef" class="cpt-chart" />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import echarts from '@/utils/echarts'
import { getComputedPointValues, type ComputedPointValue } from '@/api/computedPoint'
import { usePolling } from '@/composables/usePageData'

/**
 * 大屏虚拟点位趋势卡（暗色）：指定站点虚拟点位的 24 小时曲线。
 * value 为 null 的时段留空（ECharts 默认断开），不补 0。
 */
const props = defineProps<{
  card: { title: string; opts?: { siteId?: number; code?: string } }
}>()

const chartRef = ref<HTMLElement>()
let chart: echarts.ECharts | null = null

async function load() {
  const siteId = props.card.opts?.siteId
  const code = props.card.opts?.code
  if (!siteId || !code || !chartRef.value) {
    return
  }
  try {
    const rows = (await getComputedPointValues(siteId, code)) as ComputedPointValue[]
    if (!chartRef.value) return
    if (!chart) {
      chart = echarts.init(chartRef.value)
    }
    chart.setOption({
      backgroundColor: 'transparent',
      tooltip: { trigger: 'axis' },
      grid: { left: 48, right: 16, top: 16, bottom: 26 },
      xAxis: {
        type: 'category',
        data: rows.map((r) => (r.time.length >= 16 ? r.time.slice(11, 16) : r.time)),
        axisLabel: { color: '#9fc5f8' },
        axisLine: { lineStyle: { color: '#2a4a75' } }
      },
      yAxis: { type: 'value', axisLabel: { color: '#9fc5f8' }, splitLine: { lineStyle: { color: '#2a4a75', type: 'dashed' } } },
      series: [
        {
          name: props.card.title,
          type: 'line',
          smooth: true,
          symbol: 'none',
          connectNulls: false,
          data: rows.map((r) => r.value),
          lineStyle: { color: '#4ade80' },
          itemStyle: { color: '#4ade80' },
          areaStyle: { opacity: 0.15 }
        }
      ]
    })
  } catch {
    /* 空态：点位不存在/无数据时留白 */
  }
}

function resize() {
  chart?.resize()
}

onMounted(() => {
  void load()
  window.addEventListener('resize', resize)
})

usePolling(() => void load(), 60_000)

onBeforeUnmount(() => {
  window.removeEventListener('resize', resize)
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.cpt-chart {
  width: 100%;
  height: calc(100% - 8px);
}
</style>
