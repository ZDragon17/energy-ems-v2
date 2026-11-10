<template>
  <div class="ai-card">
    <div class="card-head">
      <span class="card-title">AI 光伏出力预测</span>
      <span class="card-sub">容量取站点台账「光伏装机容量」 · 晴朗系数法</span>
      <AiSiteSelect v-model="siteId" />
    </div>

    <AiErrorAlert label="光伏预测" :biz-error="load.bizError.value" :fail-error="load.failError.value" @retry="load.load(siteId)" />

    <div v-if="result" class="rec-meta">
      <span class="meta-note">预测口径：{{ basisLabel }} · 样本 {{ result.sampleDays }} 天</span>
    </div>

    <div v-loading="load.loading.value">
      <div v-if="result" ref="chartEl" class="pv-chart" />
      <el-empty
        v-else-if="!load.loading.value && !load.bizError.value && !load.failError.value"
        :image-size="60"
        description="暂无预测数据"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import echarts from '@/utils/echarts'
import type { ECharts } from '@/utils/echarts'
import AiSiteSelect from './AiSiteSelect.vue'
import AiErrorAlert from './AiErrorAlert.vue'
import { useSiteScopedLoad } from './useSiteScopedLoad'
import { getPvForecast, type ForecastResult } from '@/api/ai'

/** 口径 code → 中文（与后端 ForecastResult.basis 对应） */
const BASIS_LABELS: Record<string, string> = {
  'history-calibrated': '历史实发校准',
  theoretical: '理论曲线（历史不足）'
}

const siteId = ref<number | null>(null)
const load = useSiteScopedLoad<ForecastResult>((id) => getPvForecast(id))
const result = load.data

const basisLabel = computed(() =>
  result.value ? (BASIS_LABELS[result.value.basis] || result.value.basis) : '')

const chartEl = ref<HTMLElement>()
let chart: ECharts | null = null

onMounted(() => {
  watch(siteId, (id) => void load.load(id))
  // 首次挂载时若已有站点（AiSiteSelect 同 onMounted 发出默认站点），直接触发一次加载
  if (siteId.value != null) {
    void load.load(siteId.value)
  }
})

watch(
  () => result.value?.points,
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
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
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
.rec-meta {
  font-size: 13px;
  color: var(--text-primary);
  margin-bottom: 8px;
}
.meta-note {
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
