<template>
  <PageContainer>
    <template #title>收益报表</template>
    <template #description>月度收益走势与构成分解 · 数据口径与账单一致</template>
    <template #actions>
      <el-button type="primary" :icon="Download" :loading="exporting" @click="onExport">导出月度报表</el-button>
    </template>

    <el-row :gutter="16">
      <el-col :span="16">
        <ChartCard title="月收益走势" subtitle="元" :loading="trend.loading.value" :error="trend.error.value" :empty="trendEmpty" :option="barOption" height="360px" @retry="trend.reload" />
      </el-col>
      <el-col :span="8">
        <ChartCard title="收益构成分解" subtitle="元" :loading="composition.loading.value" :error="composition.error.value" :empty="compositionEmpty" :option="pieOption" height="360px" @retry="composition.reload" />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="24">
        <div class="detail-card">
          <!-- 取最新一期月账单（/billing/composition 按最近账期返回构成） -->
          <div class="detail-head">本月明细</div>
          <el-descriptions :column="4" border>
            <el-descriptions-item label="电度电费">¥ {{ fmtMoney(arbitrage) }}</el-descriptions-item>
            <el-descriptions-item label="需量电费">¥ {{ fmtMoney(demand) }}</el-descriptions-item>
            <el-descriptions-item label="服务费收入（暂未接入）">¥ {{ fmtMoney(service) }}</el-descriptions-item>
            <el-descriptions-item label="合计">¥ {{ fmtMoney(total) }}</el-descriptions-item>
          </el-descriptions>
        </div>
      </el-col>
    </el-row>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Download } from '@element-plus/icons-vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase, pieChartBase } from '@/utils/chartTheme'
import { fmtMoney } from '@/utils/format'
import { getRevenueComposition, exportMonthly } from '@/api/billing'
import request from '@/api/request'
import type { RevenueCompositionItem } from '@/api/billing'

const MONTHS = ['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月']

/** 月收益走势：revenue_daily 按月聚合 */
const trend = usePageData<{ month: number; value: number }[]>(() =>
  request.get<unknown, { month: number; value: number }[]>('/dashboard/revenue-monthly')
)
const composition = usePageData<RevenueCompositionItem[]>(() => getRevenueComposition())

const trendEmpty = computed(() => !(trend.data.value ?? []).some((t) => t.value > 0))
const compositionEmpty = computed(() => !(composition.data.value ?? []).some((d) => d.value > 0))

const monthValues = computed(() => {
  const values = new Array(12).fill(0)
  for (const it of trend.data.value ?? []) {
    if (it.month >= 1 && it.month <= 12) values[it.month - 1] = it.value
  }
  return values
})

const barOption = computed(() =>
  barChartBase(MONTHS, monthValues.value, { name: '月收益', unit: ' 元', colorIndex: 1 })
)

const compositionData = computed(() => composition.data.value ?? [])
// 后端 composition 当前仅有中文名（电度/需量电费支出口径），Wave C 加 code 前沿用 includes 匹配
const arbitrage = computed(() => compositionData.value.find((i) => i.name.includes('套利'))?.value ?? 0)
const demand = computed(() => compositionData.value.find((i) => i.name.includes('需量'))?.value ?? 0)
const service = computed(() => compositionData.value.find((i) => i.name.includes('服务'))?.value ?? 0)
const total = computed(() => arbitrage.value + demand.value + service.value)

const pieOption = computed(() => pieChartBase(compositionData.value, ' 元'))

const exporting = ref(false)
async function onExport() {
  exporting.value = true
  try {
    const blob = (await exportMonthly()) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `monthly-report-${new Date().toISOString().slice(0, 10)}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}
</script>

<style scoped>
.detail-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  padding: 16px;
}
.detail-head {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 12px;
}
</style>
