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
      <polygon points="16,4 26.4,10 26.4,22 16,28 5.6,22 5.6,10" fill="none" class="mark-hex" />
      <line x1="16" y1="16" x2="16" y2="4" class="mark-spoke" />
      <line x1="16" y1="16" x2="26.4" y2="10" class="mark-spoke" />
      <line x1="16" y1="16" x2="26.4" y2="22" class="mark-spoke" />
      <line x1="16" y1="16" x2="16" y2="28" class="mark-spoke" />
      <line x1="16" y1="16" x2="5.6" y2="22" class="mark-spoke" />
      <line x1="16" y1="16" x2="5.6" y2="10" class="mark-spoke" />
      <circle cx="16" cy="16" r="3" class="mark-core" />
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
  width: 30px;
  height: 30px;
  flex-shrink: 0;
  filter: drop-shadow(0 2px 6px color-mix(in srgb, var(--brand-600) 40%, transparent));
}
.mark-hex {
  stroke: var(--brand-600);
  stroke-width: 2.6;
  stroke-linejoin: round;
}
.mark-spoke {
  stroke: var(--brand-600);
  stroke-width: 2.2;
  stroke-linecap: round;
}
.mark-core {
  fill: var(--brand-600);
}
.logo-text {
  font-size: 15px;
  font-weight: 650;
  letter-spacing: -0.01em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 200px;
  min-width: 0;
  color: var(--text-primary);
}
</style>
