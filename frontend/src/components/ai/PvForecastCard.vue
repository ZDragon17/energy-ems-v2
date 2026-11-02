<template>
  <div class="ai-card">
    <div class="card-head">
      <span class="card-title">AI 光伏出力预测</span>
      <span class="card-sub">容量取站点台账「光伏装机容量」 · 晴朗系数法</span>
      <AiSiteSelect v-model="siteId" />
    </div>

    <AiErrorAlert label="光伏预测" :biz-error="load.bizError.value" :fail-error="load.failError.value" @retry="load.load(siteId)" />

    <div v-loading="load.loading.value">
      <div v-if="points" ref="chartEl" class="pv-chart" />
      <el-empty
        v-else-if="!load.loading.value && !load.bizError.value && !load.failError.value"
        :image-size="60"
        description="暂无预测数据"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts'
import AiSiteSelect from './AiSiteSelect.vue'
import AiErrorAlert from './AiErrorAlert.vue'
import { useSiteScopedLoad } from './useSiteScopedLoad'
import { getPvForecast, type ForecastPoint } from '@/api/ai'

const siteId = ref<number | null>(null)
const load = useSiteScopedLoad<ForecastPoint[]>((id) => getPvForecast(id))
const points = load.data

const chartEl = ref<HTMLElement>()
let chart: echarts.ECharts | null = null

onMounted(() => {
  watch(siteId, (id) => void load.load(id))
  // 首次挂载时若已有站点（AiSiteSelect 同 onMounted 发出默认站点），直接触发一次加载
  if (siteId.value != null) {
    void load.load(siteId.value)
  }
})

watch(
  () => points.value,
  async (v) => {
    if (!v) return
    await nextTick()
    if (!chartEl.value) return
    if (!chart) chart = echarts.init(chartEl.value)
    chart.setOption({
      grid: { left: 48, right: 16, top: 16, bottom: 28 },
      tooltip: { trigger: 'axis', valueFormatter: (x: unknown) => `${Number(x).toFixed(1)} kW` },
      xAxis: { type: 'category', data: v.map((p) => `${p.hour}时`) },
      yAxis: { type: 'value', name: 'kW' },
      series: [
        {
          name: '预测出力',
          type: 'line',
          smooth: true,
          symbol: 'circle',
          symbolSize: 5,
          data: v.map((p) => p.value),
          areaStyle: { opacity: 0.15 }
        }
      ]
    })
  }
)

onBeforeUnmount(() => {
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.ai-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  padding: 16px;
}
.card-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.card-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
}
.card-sub {
  font-size: 12px;
  color: var(--text-secondary);
  flex: 1;
}
.pv-chart {
  width: 100%;
  height: 240px;
}
</style>
