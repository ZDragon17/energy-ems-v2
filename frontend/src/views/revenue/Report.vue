<template>
  <div>
    <el-card shadow="never" style="margin-bottom: 16px">
      <div class="card-head">
        <span>月收益走势（单位：元）</span>
        <el-button type="primary" :icon="Download" @click="onExport">导出月度报表</el-button>
      </div>
      <TrendChart :option="barOption" height="360px" />
    </el-card>

    <el-row :gutter="16">
      <el-col :span="12">
        <el-card shadow="never">
          <template #header>收益构成分解</template>
          <TrendChart :option="pieOption" height="320px" />
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card shadow="never">
          <template #header>本月明细</template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="套利收益">¥ {{ arbitrage.toFixed(2) }}</el-descriptions-item>
            <el-descriptions-item label="需量管理收益">¥ {{ demand.toFixed(2) }}</el-descriptions-item>
            <el-descriptions-item label="服务费收入">¥ {{ service.toFixed(2) }}</el-descriptions-item>
            <el-descriptions-item label="合计">¥ {{ total.toFixed(2) }}</el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Download } from '@element-plus/icons-vue'
import TrendChart from '@/components/TrendChart.vue'
import {
  monthlyRevenue,
  getRevenueComposition,
  exportMonthly
} from '@/api/billing'
import request from '@/api/request'

const months = ref(['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'])
const monthValues = ref<number[]>(new Array(12).fill(0))

const composition = ref<{ name: string; value: number }[]>([])

onMounted(async () => {
  // 月收益走势：revenue_daily 按月聚合（后端 dashboard/revenue-monthly）
  try {
    const trend = await request.get<unknown, { month: number; value: number }[]>(
      '/dashboard/revenue-monthly'
    )
    if (Array.isArray(trend)) {
      const values = new Array(12).fill(0)
      for (const it of trend) {
        if (it.month >= 1 && it.month <= 12) values[it.month - 1] = it.value
      }
      monthValues.value = values
    }
  } catch {
    /* 取不到数据保持全 0 */
  }
  try {
    const r = await monthlyRevenue({})
    if (r?.items?.length) composition.value = r.items
  } catch {
    /* use mock */
  }
  try {
    const c = await getRevenueComposition()
    if (c?.length) composition.value = c
  } catch {
    /* use mock */
  }
})

const arbitrage = computed(() =>
  composition.value.find((i) => i.name.includes('套利'))?.value || 0
)
const demand = computed(() => composition.value.find((i) => i.name.includes('需量'))?.value || 0)
const service = computed(() => composition.value.find((i) => i.name.includes('服务'))?.value || 0)
const total = computed(() => arbitrage.value + demand.value + service.value)

const barOption = computed(() => ({
  tooltip: { trigger: 'axis' as const, formatter: '{b}: ¥{c}' },
  grid: { left: 60, right: 30, top: 30, bottom: 30 },
  xAxis: { type: 'category' as const, data: months.value },
  yAxis: { type: 'value' as const, name: '元' },
  series: [
    { type: 'bar' as const, data: monthValues.value, itemStyle: { color: '#67c23a' }, barWidth: 24 }
  ]
}))

const pieOption = computed(() => ({
  tooltip: { trigger: 'item' as const, formatter: '{b}: ¥{c} ({d}%)' },
  legend: { bottom: 0 },
  series: [
    {
      type: 'pie' as const,
      radius: ['40%', '65%'],
      label: { formatter: '{b}\n{d}%' },
      data: composition.value
    }
  ]
}))

async function onExport() {
  try {
    const blob = (await exportMonthly()) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `monthly-report-${Date.now()}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } catch {
    /* ignore */
  }
}
</script>

<style scoped>
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
</style>
