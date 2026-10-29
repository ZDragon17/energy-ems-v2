<template>
  <el-card shadow="never">
    <template #header>
      各站点用电排名（近 7 天）
      <el-tag v-if="!loading && !rows.length" style="margin-left: 8px" type="info" size="small">暂无数据</el-tag>
    </template>
    <TrendChart v-loading="loading" :option="barOption" height="420px" />
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import TrendChart from '@/components/TrendChart.vue'
import request from '@/api/request'

interface RankItem {
  name: string
  value: number
}

const rows = ref<RankItem[]>([])
const loading = ref(false)

onMounted(async () => {
  loading.value = true
  try {
    const r = await request.get<unknown, RankItem[]>('/dashboard/energy-ranking', {
      params: { days: 7 }
    })
    if (Array.isArray(r)) rows.value = r
  } catch {
    /* 请求失败保持空态 */
  } finally {
    loading.value = false
  }
})

const barOption = computed(() => ({
  tooltip: { trigger: 'axis' as const, formatter: '{b}: {c} kWh' },
  grid: { left: 60, right: 30, top: 30, bottom: 40 },
  xAxis: { type: 'category' as const, data: rows.value.map((d) => d.name) },
  yAxis: { type: 'value' as const, name: 'kWh' },
  series: [
    {
      type: 'bar' as const,
      data: rows.value.map((d) => d.value),
      itemStyle: { color: '#409eff' },
      barWidth: 36,
      label: { show: true, position: 'top' as const }
    }
  ]
}))
</script>
