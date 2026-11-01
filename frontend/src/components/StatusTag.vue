<template>
  <el-tag :type="type" :effect="effect" disable-transitions>{{ text }}</el-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'

/** 状态/级别文案与颜色的全站统一映射，禁止页面各自写死 */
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
  // 数字状态归一（后端 status 常以 1/0 tinyint 返回）
  '1': { text: '启用', type: 'success' },
  '0': { text: '停用', type: 'info' }
}

const props = defineProps<{
  value: string | number | null | undefined
  /** 未知值时展示的兜底文案（默认原样展示 value） */
  fallbackText?: string
  effect?: 'light' | 'dark' | 'plain'
}>()

const mapped = computed(() =>
  props.value == null ? undefined : STATUS_MAP[String(props.value)]
)
const text = computed(() => mapped.value?.text ?? props.fallbackText ?? String(props.value ?? '--'))
const type = computed(() => mapped.value?.type ?? 'info')
</script>
