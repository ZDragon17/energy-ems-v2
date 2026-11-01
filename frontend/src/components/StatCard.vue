<template>
  <div class="stat-card">
    <div class="stat-icon" :style="{ background: iconBg }">
      <el-icon :size="20" color="#fff">
        <component :is="icon" />
      </el-icon>
    </div>
    <div class="stat-main">
      <div class="stat-label">{{ label }}</div>
      <div class="stat-value">
        <span class="num">{{ displayValue }}</span>
        <span v-if="suffix" class="suffix">{{ suffix }}</span>
        <span v-if="prefix" class="suffix">{{ prefix }}</span>
      </div>
      <div v-if="$slots.extra" class="stat-extra">
        <slot name="extra" />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

// KPI 卡：value 传原始数值走 fmtNum，传字符串则原样展示（如 "--"）
const props = defineProps<{
  label: string
  value: number | string
  suffix?: string
  prefix?: string
  /** 全局注册的图标组件名（@element-plus/icons-vue）或组件对象 */
  icon?: object | string
  tone?: 'brand' | 'success' | 'warning' | 'danger'
}>()

const TONE_BG: Record<string, string> = {
  brand: 'linear-gradient(135deg, #2563eb, #3b82f6)',
  success: 'linear-gradient(135deg, #16a34a, #22c55e)',
  warning: 'linear-gradient(135deg, #d97706, #f59e0b)',
  danger: 'linear-gradient(135deg, #dc2626, #ef4444)'
}

const iconBg = computed(() => TONE_BG[props.tone ?? 'brand'])
const displayValue = computed(() =>
  typeof props.value === 'number'
    ? props.value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
    : props.value
)
</script>

<style scoped>
.stat-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 18px;
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  box-shadow: var(--card-shadow);
}
.stat-icon {
  width: 44px;
  height: 44px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.stat-main {
  min-width: 0;
}
.stat-label {
  font-size: 13px;
  color: var(--text-secondary);
}
.stat-value {
  margin-top: 4px;
  display: flex;
  align-items: baseline;
  gap: 4px;
}
.num {
  font-size: 22px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
}
.suffix {
  font-size: 12px;
  color: var(--text-muted);
}
.stat-extra {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
