<template>
  <div class="stat-card">
    <div class="stat-top">
      <span class="stat-label">{{ label }}</span>
      <span v-if="icon" class="stat-icon" :class="tone ?? 'brand'">
        <el-icon :size="15"><component :is="icon" /></el-icon>
      </span>
    </div>
    <!-- loading 态：数值区出骨架条（R41 弱网实测：慢网下 KPI 空白跳变无等待反馈） -->
    <div v-if="loading" class="stat-value num">
      <el-skeleton style="width: 70%" :rows="1" animated />
    </div>
    <div v-else class="stat-value num">
      <span v-if="prefix" class="affix">{{ prefix }}</span>
      <span class="num-main">{{ displayValue }}</span>
      <span v-if="suffix" class="affix">{{ suffix }}</span>
    </div>
    <div v-if="$slots.extra" class="stat-extra">
      <slot name="extra" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

// KPI 卡：value 传原始数值走 fmtNum，传字符串则原样展示（如 "--"）
// 视觉：Apple 式大数字 KPI —— 弱化图标块，标签小字在上、数值为主体
const props = defineProps<{
  label: string
  value: number | string
  suffix?: string
  prefix?: string
  /** 全局注册的图标组件名（@element-plus/icons-vue）或组件对象 */
  icon?: object | string
  tone?: 'brand' | 'success' | 'warning' | 'danger'
  /** 数据加载中：数值区显示骨架条而非空值（弱网/慢查询等待反馈） */
  loading?: boolean
}>()

const displayValue = computed(() =>
  typeof props.value === 'number'
    ? props.value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
    : props.value
)
</script>

<style scoped>
.stat-card {
  padding: 18px 20px 16px;
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}
.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--card-shadow-hover);
}
.stat-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.stat-label {
  font-size: 13px;
  color: var(--text-secondary);
}
.stat-icon {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.stat-icon.brand {
  background: color-mix(in srgb, var(--brand-600) 12%, transparent);
  color: var(--brand-600);
}
.stat-icon.success {
  background: color-mix(in srgb, var(--success-500) 14%, transparent);
  color: var(--success-text);
}
.stat-icon.warning {
  background: color-mix(in srgb, var(--warning-500) 16%, transparent);
  color: var(--warning-text);
}
.stat-icon.danger {
  background: color-mix(in srgb, var(--danger-500) 13%, transparent);
  color: var(--danger-text);
}
.stat-value {
  margin-top: 10px;
  display: flex;
  align-items: baseline;
  gap: 5px;
}
.num-main {
  font-size: 28px;
  font-weight: 650;
  line-height: 1.1;
  color: var(--text-primary);
}
.affix {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-muted);
}
.stat-extra {
  margin-top: 8px;
  font-size: 12px;
  color: var(--text-muted);
}
</style>
