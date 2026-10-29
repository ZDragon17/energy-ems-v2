<template>
  <el-card shadow="hover" class="metric">
    <div class="label">{{ label }}</div>
    <div class="value">
      <span v-if="prefix" class="prefix">{{ prefix }}</span>
      {{ value }}
      <span v-if="suffix" class="suffix">{{ suffix }}</span>
    </div>
    <div v-if="hint" class="hint">{{ hint }}</div>
  </el-card>
</template>

<script setup lang="ts">
defineProps<{
  label: string
  value: string | number
  prefix?: string
  suffix?: string
  hint?: string
}>()
</script>

<style scoped>
.metric {
  border-radius: 8px;
}
.label {
  color: #909399;
  font-size: 13px;
}
.value {
  font-size: 26px;
  font-weight: 600;
  color: #1f2d3d;
  margin-top: 8px;
}
.prefix {
  font-size: 16px;
  margin-right: 2px;
}
.suffix {
  font-size: 13px;
  color: #909399;
  margin-left: 4px;
  font-weight: 400;
}
.hint {
  margin-top: 6px;
  color: #67c23a;
  font-size: 12px;
}
</style>
