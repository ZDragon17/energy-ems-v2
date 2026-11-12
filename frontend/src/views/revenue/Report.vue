<template>
  <PageContainer>
    <template #title>收益报表</template>
    <template #description>月度收益走势、投资回收测算、账单与日收益明细 · 数据口径与账单一致</template>
    <template #actions>
    <el-button type="primary" :icon="Download" :loading="exporting" @click="onExport">导出月账单</el-button>
    </template>

    <el-tabs v-model="tab" class="report-tabs">
      <el-tab-pane label="收益总览" name="overview">
        <el-row :gutter="16">
          <el-col :span="16">
            <ChartCard title="月收益走势" subtitle="元" :loading="trend.loading.value" :error="trend.error.value" :empty="trendEmpty" :option="barOption" height="360px" @retry="trend.reload" />
          </el-col>
          <el-col :span="8">
            <ChartCard title="收益构成分解" subtitle="元" :loading="composition.loading.value" :error="composition.error.value" :empty="compositionEmpty" :option="pieOption" height="360px" @retry="composition.reload">
              <!-- /billing/composition 恒返回三项（无账单时取当前月、值全 0），两种成因无法区分：空态文案并列说明 -->
              <template #empty>
                <el-empty :image-size="72" description="最近账期暂无收益数据（无月账单或本期各项收益均为 0）" />
              </template>
            </ChartCard>
          </el-col>
        </el-row>

        <el-row :gutter="16" style="margin-top: 16px">
          <el-col :span="24">
            <div class="detail-card">
              <!-- 取最新一期月账单（/billing/composition 按最近账期返回构成） -->
              <div class="detail-head">{{ detailTitle }}</div>
              <!-- 需量电费为 0 的口径说明：正式月单需配置需量进线表（energy.billing.demand.meters-by-site），
                   未配置按 0 计（宁可少计）；储能削峰收益在日收益的「需量节省」分项（R65 起接入） -->
              <el-tooltip placement="top" content="需量电费来自月账单：站点需在系统配置正式需量进线表后出具，未配置时按 0 计（宁可少计）。储能削峰的需量节省计入日收益。">
                <el-descriptions :column="4" border>
                  <el-descriptions-item label="电度电费">¥ {{ fmtMoney(arbitrage) }}</el-descriptions-item>
                  <el-descriptions-item label="需量电费">¥ {{ fmtMoney(demand) }}</el-descriptions-item>
                  <el-descriptions-item label="服务费收入">¥ {{ fmtMoney(service) }}</el-descriptions-item>
                  <el-descriptions-item label="合计">¥ {{ fmtMoney(total) }}</el-descriptions-item>
                </el-descriptions>
              </el-tooltip>
            </div>
          </el-col>
        </el-row>
      </el-tab-pane>

      <el-tab-pane label="投资回收" name="investment">
        <InvestmentPayback />
      </el-tab-pane>

      <el-tab-pane label="日收益明细" name="daily">
        <DailyRevenueTab />
      </el-tab-pane>

      <!-- 生成账单是管理员动作（后端 @SaCheckRole），非管理员不渲染入口 -->
      <el-tab-pane v-if="isAdmin" label="账单管理" name="bills">
        <BillAdminTab />
      </el-tab-pane>
    </el-tabs>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Download } from '@element-plus/icons-vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import InvestmentPayback from '@/components/report/InvestmentPayback.vue'
import BillAdminTab from '@/components/report/BillAdminTab.vue'
import DailyRevenueTab from '@/components/report/DailyRevenueTab.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase, pieChartBase } from '@/utils/chartTheme'
import { fmtMoney } from '@/utils/format'
import { getRevenueComposition, exportMonthly } from '@/api/billing'
import request from '@/api/request'
import type { RevenueCompositionItem } from '@/api/billing'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const tab = ref('overview')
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
// 按后端稳定 code 匹配，避免中文显示名改动导致明细卡静默归零
const arbitrage = computed(() => compositionData.value.find((i) => i.code === 'energyFee')?.value ?? 0)
const demand = computed(() => compositionData.value.find((i) => i.code === 'demandFee')?.value ?? 0)
const service = computed(() => compositionData.value.find((i) => i.code === 'serviceFee')?.value ?? 0)
/** 标题按数据实际账期显示：月初时数据是上月账单，写“本月”会误导 */
const detailTitle = computed(() => {
  const month = compositionData.value.find((i) => i.month)?.month
  return month ? `${month} 明细` : '最近账期明细'
})
const total = computed(() => arbitrage.value + demand.value + service.value)

const pieOption = computed(() => pieChartBase(compositionData.value, ' 元'))

const exporting = ref(false)
/** 最近账期（composition 返回；导出按此月取数并命名，与页面明细一致） */
const latestPeriod = computed(() => compositionData.value.find((i) => i.month)?.month as string | undefined)
async function onExport() {
  exporting.value = true
  try {
    const blob = (await exportMonthly(latestPeriod.value ? Number(latestPeriod.value.slice(0, 4)) : undefined)) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    // 与导出内容一致：按最近账期命名，而非导出当天（否则用户拿到 11 月名 10 月数的文件）
    a.download = `月账单-${latestPeriod.value ?? new Date().toISOString().slice(0, 10)}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}
</script>

<style scoped>
.report-tabs {
  background: transparent;
}
.detail-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px;
}
.detail-head {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 12px;
}
</style>
