<template>
  <div class="brand-logo" :class="{ collapsed }">
    <img
      v-if="appStore.logoUrl && !logoBroken"
      :src="appStore.logoUrl"
      class="logo-img"
      alt="logo"
      @error="logoBroken = true"
    />
    <svg v-else class="logo-mark" viewBox="0 0 32 32" aria-hidden="true">
      <rect x="2" y="2" width="28" height="28" rx="7" class="mark-bg" />
      <path d="M17.8 6 9.5 18.2h5.2L13.6 26l8.9-12.6h-5.4L17.8 6z" class="mark-bolt" />
    </svg>
    <span v-if="!collapsed" class="logo-text">{{ appStore.systemName }}</span>
  </div>
</template>

<script setup lang="ts">
// 品牌标：内联 SVG 兜底（旧实现 logoUrl 404 时显示破图，A5 硬伤）
import { ref, watch } from 'vue'
import { useAppStore } from '@/stores/app'

defineProps<{ collapsed?: boolean }>()

const appStore = useAppStore()
const logoBroken = ref(false)

watch(
  () => appStore.logoUrl,
  () => {
    logoBroken.value = false
  }
)
</script>

<style scoped>
.brand-logo {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  height: var(--header-height);
  overflow: hidden;
}
.logo-img {
  width: 28px;
  height: 28px;
  object-fit: contain;
  flex-shrink: 0;
}
.logo-mark {
  width: 28px;
  height: 28px;
  flex-shrink: 0;
}
.mark-bg {
  fill: var(--brand-600);
}
.mark-bolt {
  fill: #fff;
}
.logo-text {
  font-size: 15px;
  font-weight: 600;
  white-space: nowrap;
  color: var(--text-primary);
}
</style>
