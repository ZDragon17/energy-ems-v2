<template>
  <el-alert
    v-if="bizError"
    type="warning"
    :closable="false"
    show-icon
    :title="`${label}：${bizError}`"
  >
    <template #default>
      <span>可由管理员到</span>
      <router-link v-if="isAdmin" to="/asset/devices" class="ai-alert-link">设备管理</router-link>
      <span v-else>设备管理（需管理员）</span>
      <span>接入对应采集设备，或到</span>
      <router-link v-if="isAdmin" to="/asset/sites" class="ai-alert-link">站点台账</router-link>
      <span v-else>站点台账（需管理员）</span>
      <span>补全配置后重试。</span>
    </template>
  </el-alert>
  <el-alert v-else-if="failError" type="error" :closable="false" show-icon :title="`${label}加载失败：${failError}`">
    <el-button size="small" type="primary" link @click="$emit('retry')">重试</el-button>
  </el-alert>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useUserStore } from '@/stores/user'

/**
 * AI 卡片就地错误提示：业务错误（台账未配置/无历史数据）与服务故障分开展示。
 * 站点管理页仅管理员可进，非管理员不渲染跳转链接，避免点了被路由守卫弹回。
 */
defineProps<{ label: string; bizError: string; failError: string }>()
defineEmits<{ retry: [] }>()

const isAdmin = computed(() => useUserStore().isAdmin)
</script>

<style scoped>
.ai-alert-link {
  color: var(--el-color-primary);
  margin: 0 2px;
}
</style>
