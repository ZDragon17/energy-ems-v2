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
  max-width: 1680px;
  margin: 0 auto;
}
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}
.page-title {
  margin: 0;
  font-size: 22px;
  font-weight: 650;
  color: var(--text-primary);
  line-height: 1.3;
  letter-spacing: -0.015em;
}
.page-desc {
  margin: 6px 0 0;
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
