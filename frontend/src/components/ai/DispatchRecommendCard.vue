<template>
  <div class="ai-card">
    <div class="card-head">
      <span class="card-title">AI 充放电建议</span>
      <span class="card-sub">谷充峰放 · 时段与价差来自生效分时电价</span>
      <AiSiteSelect v-model="siteId" />
    </div>

    <AiErrorAlert label="调度建议" :biz-error="load.bizError.value" :fail-error="load.failError.value" @retry="load.load(siteId)" />

    <div v-loading="load.loading.value">
      <div v-if="rec" class="rec-meta">
        <span>预期日套利收益：<b class="money">¥ {{ fmtMoney(rec.expectedArbitrage) }}</b></span>
        <span class="meta-note">功率上限取站点台账「储能额定功率」</span>
      </div>
      <div v-if="rec" ref="chartEl" class="rec-chart" />
      <el-empty v-else-if="!load.loading.value && !load.bizError.value && !load.failError.value" :image-size="60" description="暂无建议数据" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import echarts from '@/utils/echarts'
import type { ECharts } from '@/utils/echarts'
import AiSiteSelect from './AiSiteSelect.vue'
import AiErrorAlert from './AiErrorAlert.vue'
import { useSiteScopedLoad } from './useSiteScopedLoad'
import { getDispatchRecommend, type DispatchRecommendation } from '@/api/ai'
import { fmtMoney } from '@/utils/format'
import { chartPalette } from '@/utils/chartTheme'

const siteId = ref<number | null>(null)
const load = useSiteScopedLoad<DispatchRecommendation>((id) => getDispatchRecommend(id))
const rec = load.data

const chartEl = ref<HTMLElement>()
let chart: ECharts | null = null

onMounted(() => {
  watch(siteId, (id) => void load.load(id), { immediate: false })
  // 首次站点加载完成（AiSiteSelect 同 onMounted 发出默认站点）由上面 watch 触发
  // 但若 AiSiteSelect 先于父组件 mounted 完成，首次发射可能被错过；补一次
  if (siteId.value != null) {
    void load.load(siteId.value)
  }
})

// 渲染充/放叠加柱状图
watch(
  () => rec.value,
  async (v) => {
    if (!v) return
    await nextTick()
    if (!chartEl.value) return
    if (!chart) chart = echarts.init(chartEl.value)
    chart.setOption({
      color: chartPalette(),
      grid: { left: 48, right: 16, top: 32, bottom: 28 },
      legend: { data: ['充电计划', '放电计划'], top: 0, textStyle: { fontSize: 12 } },
      tooltip: { trigger: 'axis', valueFormatter: (x: unknown) => `${Number(x).toFixed(1)} kW` },
      xAxis: { type: 'category', data: v.chargePlan.map((p) => `${p.hour}时`) },
      yAxis: { type: 'value', name: 'kW', axisLabel: { formatter: '{value}' } },
      series: [
        { name: '充电计划', type: 'bar', stack: 'plan', data: v.chargePlan.map((p) => p.value), barWidth: '55%' },
        { name: '放电计划', type: 'bar', stack: 'plan', data: v.dischargePlan.map((p) => -p.value) }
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
.rec-meta {
  display: flex;
  align-items: baseline;
  gap: 12px;
  font-size: 13px;
  color: var(--text-primary);
  margin-bottom: 8px;
}
.money {
  color: var(--el-color-success);
  font-size: 16px;
}
.meta-note {
  font-size: 12px;
  color: var(--text-secondary);
}
.rec-chart {
  width: 100%;
  height: 260px;
}
</style>
