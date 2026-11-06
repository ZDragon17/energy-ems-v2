<template>
  <div class="chart-card">
    <div class="chart-head">
      <span class="chart-title">{{ title }}</span>
      <span v-if="subtitle" class="chart-subtitle">{{ subtitle }}</span>
      <div v-if="$slots.extra" class="chart-extra">
        <slot name="extra" />
      </div>
    </div>
    <!-- 空态/加载态占住容器，避免 ECharts 在 0 高容器上 init -->
    <div v-if="error" class="chart-state">
      <el-empty :image-size="72" :description="error">
        <el-button size="small" type="primary" @click="$emit('retry')">重试</el-button>
      </el-empty>
    </div>
    <div v-else-if="loading" class="chart-state" v-loading="loading" element-loading-text="加载中" />
    <div v-else-if="empty" class="chart-state">
      <!-- 调用方可传 #empty 定制文案（如告警卡"一切正常"），缺省"暂无数据" -->
      <slot name="empty">
        <el-empty :image-size="72" description="暂无数据" />
      </slot>
    </div>
    <!-- 默认插槽优先：图表卡也可承载表格等自定义内容（如最近告警列表） -->
    <slot v-else-if="$slots.default" />
    <TrendChart v-else :option="mergedOption" :height="height" />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { EChartsOption } from 'echarts'
import TrendChart from './TrendChart.vue'
import { chartPalette, chartAxisLabel, chartSplitLine } from '@/utils/chartTheme'

/**
 * 图表卡统一壳：error/retry 态 + 全零/空数据空态（A4 硬伤：0 值切片与零线图一律不渲染）。
 * option 里的系列色/轴色未显式指定时注入主题 tokens 取值（亮暗切换自动跟随）。
 */
const props = defineProps<{
  title: string
  subtitle?: string
  /** 数据是否为空/全零（由调用方按业务口径判定，如 sum==0） */
  empty?: boolean
  loading?: boolean
  error?: string
  option: EChartsOption
  height?: string
}>()

defineEmits<{ retry: [] }>()

const mergedOption = computed<EChartsOption>(() => ({
  color: chartPalette(),
  textStyle: { color: chartAxisLabel() },
  ...props.option,
}))
</script>

<style scoped>
.chart-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 20px;
  transition: box-shadow 0.2s ease;
}
.chart-card:hover {
  box-shadow: var(--card-shadow-hover);
}
.chart-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 14px;
}
.chart-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  letter-spacing: -0.01em;
}
.chart-subtitle {
  font-size: 12px;
  color: var(--text-muted);
}
.chart-extra {
  margin-left: auto;
}
.chart-state {
  height: v-bind("height || '320px'");
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
