<template>
  <div class="page-container">
    <div v-if="title || $slots.title" class="page-head">
      <div class="page-head-main">
        <h2 class="page-title">
          <slot name="title">{{ title }}</slot>
        </h2>
        <p v-if="description || $slots.description" class="page-desc">
          <slot name="description">{{ description }}</slot>
        </p>
      </div>
      <div v-if="$slots.actions" class="page-actions">
        <slot name="actions" />
      </div>
    </div>
    <div class="page-body">
      <slot />
    </div>
  </div>
</template>

<script setup lang="ts">
// 页面壳：统一标题区/内边距/背景，替代各页自拼 el-card margin 的散乱写法
defineProps<{ title?: string; description?: string }>()
</script>

<style scoped>
.page-container {
  padding: var(--page-padding);
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}
.page-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: var(--text-primary);
  line-height: 1.4;
}
.page-desc {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--text-secondary);
}
.page-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
</style>
