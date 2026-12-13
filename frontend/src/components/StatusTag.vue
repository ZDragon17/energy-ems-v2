<template>
  <span class="s-tag" :class="type">
    <i class="dot" />
    {{ text }}
  </span>
</template>

<script setup lang="ts">
import { computed } from 'vue'

/**
 * 状态/级别文案与颜色的全站统一映射，禁止页面各自写死。
 * 视觉：胶囊点标（dot-chip）—— 语义色只上小圆点与文字，底色为同色低饱和，
 * 替代旧版整块实底 el-tag，列表里一排状态不再五颜六色。
 */
const STATUS_MAP: Record<string, { text: string; type: 'success' | 'warning' | 'danger' | 'info' | 'primary' }> = {
  // 告警级别
  urgent: { text: '紧急', type: 'danger' },
  important: { text: '重要', type: 'warning' },
  info: { text: '提示', type: 'info' },
  // 告警状态（ack=已确认，不与 recovered 混淆，A2 硬伤）
  active: { text: '活动', type: 'danger' },
  ack: { text: '已确认', type: 'warning' },
  acknowledged: { text: '已确认', type: 'warning' },
  recovered: { text: '已恢复', type: 'success' },
  // 设备状态
  online: { text: '在线', type: 'success' },
  offline: { text: '离线', type: 'info' },
  fault: { text: '故障', type: 'danger' },
  idle: { text: '空闲', type: 'info' },
  charging: { text: '充电中', type: 'primary' },
  // 站点/通用
  enabled: { text: '启用', type: 'success' },
  disabled: { text: '停用', type: 'info' },
  running: { text: '运行中', type: 'primary' },
  pending: { text: '待处理', type: 'warning' },
  failed: { text: '失败', type: 'danger' },
  completed: { text: '已完成', type: 'success' },
  settled: { text: '已结算', type: 'success' },
  unsettled: { text: '未结算', type: 'warning' },
  signed: { text: '已签约', type: 'success' },
  unsigned: { text: '未签约', type: 'info' },
  // 工单状态/优先级（WorkOrder.java：open/processing/resolved/closed；urgent/high/normal/low）
  open: { text: '待处理', type: 'warning' },
  processing: { text: '处理中', type: 'primary' },
  resolved: { text: '已处理', type: 'success' },
  closed: { text: '已关闭', type: 'info' },
  high: { text: '高', type: 'danger' },
  normal: { text: '普通', type: 'info' },
  // 策略版本状态（dispatch_strategy.status：draft/canary/active/retired）
  draft: { text: '草稿', type: 'info' },
  canary: { text: '灰度中', type: 'warning' },
  retired: { text: '已退役', type: 'info' },
  // VPP 签约状态（VppSigning：signed/terminated）
  terminated: { text: '已解约', type: 'info' },
  // 数字状态归一（后端 status 常以 1/0 tinyint 返回）
  '1': { text: '启用', type: 'success' },
  '0': { text: '停用', type: 'info' }
}

const props = defineProps<{
  value: string | number | null | undefined
  /** 未知值时展示的兜底文案（默认原样展示 value） */
  fallbackText?: string
}>()

const mapped = computed(() =>
  props.value == null ? undefined : STATUS_MAP[String(props.value)]
)
const text = computed(() => mapped.value?.text ?? props.fallbackText ?? String(props.value ?? '--'))
const type = computed(() => mapped.value?.type ?? 'info')
</script>

<style scoped>
.s-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 1px 10px 1px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  line-height: 20px;
  white-space: nowrap;
}
.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
}
.s-tag.success {
  background: color-mix(in srgb, var(--success-500) 12%, transparent);
  color: var(--success-text);
}
.s-tag.success .dot {
  background: var(--success-500);
}
.s-tag.warning {
  background: color-mix(in srgb, var(--warning-500) 14%, transparent);
  color: var(--warning-text);
}
.s-tag.warning .dot {
  background: var(--warning-500);
}
.s-tag.danger {
  background: color-mix(in srgb, var(--danger-500) 11%, transparent);
  color: var(--danger-text);
}
.s-tag.danger .dot {
  background: var(--danger-500);
}
.s-tag.info {
  background: color-mix(in srgb, var(--info-500) 13%, transparent);
  color: var(--info-text);
}
.s-tag.info .dot {
  background: var(--info-500);
}
.s-tag.primary {
  background: color-mix(in srgb, var(--brand-600) 11%, transparent);
  color: var(--brand-600);
}
.s-tag.primary .dot {
  background: var(--brand-600);
}
</style>
