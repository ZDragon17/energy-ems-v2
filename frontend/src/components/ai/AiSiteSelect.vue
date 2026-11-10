<template>
  <el-select
    :model-value="modelValue"
    :loading="loading"
    :disabled="loading || sites.length === 0"
    :placeholder="loading ? '加载站点中' : '暂无可选站点'"
    size="small"
    style="width: 200px"
    @update:model-value="(v: number) => emit('update:modelValue', v)"
  >
    <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
  </el-select>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { listSites, type Site } from '@/api/site'

/**
 * AI 卡片共用站点选择器：两处卡片各自请求站点列表（不引入全局 store），
 * 加载完成后默认选中第一个站点并通过 v-model 通知父级触发首次预测。
 */
defineProps<{ modelValue: number | null }>()
const emit = defineEmits<{ 'update:modelValue': [id: number | null] }>()

const sites = ref<Site[]>([])
const loading = ref(true)

onMounted(async () => {
  try {
    const page = await listSites({ pageNum: 1, pageSize: 100 })
    sites.value = page.records ?? page.list ?? []
  } catch {
    // 请求层已统一提示；保持空列表，选择器显示"暂无可选站点"
    sites.value = []
  } finally {
    loading.value = false
  }
  emit('update:modelValue', sites.value[0]?.id ?? null)
})
</script>
