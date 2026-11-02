<template>
  <!-- 包装 uni-app 内置 switch：vue-tsc 把 <switch> 当 SVG 元素报事件类型错，
       统一在此收口，业务页只面对干净的 change 事件 -->
  <switch :checked="checked" :color="color" :disabled="disabled" @change="onChange" />
</template>

<script setup lang="ts">
defineProps<{
  checked?: boolean
  color?: string
  disabled?: boolean
}>()

const emit = defineEmits<{ change: [value: boolean] }>()

function onChange(e: unknown) {
  emit('change', Boolean((e as { detail?: { value?: boolean } })?.detail?.value))
}
</script>
