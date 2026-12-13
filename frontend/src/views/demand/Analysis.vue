<template>
  <PageContainer>
    <template #title>需量分析</template>
    <template #description>需量电费趋势 · 与电费账单同口径，仅展示分析用途</template>

    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="siteId" placeholder="站点" style="width: 200px">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-date-picker
          v-model="range"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="起始日"
          end-placeholder="结束日（不含）"
          style="width: 260px"
          @change="reloadAll"
        />
        <el-button type="primary" :disabled="!canLoad" :loading="summary.loading.value" @click="reloadAll">
          查询
        </el-button>
      </div>

      <template v-if="summary.data.value">
        <el-row :gutter="16" style="margin-top: 12px">
          <el-col :span="6">
            <div class="stat"><div class="stat-num">¥ {{ fmtMoney(summary.data.value.demandFee) }}</div><div class="stat-label">日单需量费（日单不计，恒 0）</div></div>
          </el-col>
          <el-col :span="6">
            <div class="stat"><div class="stat-num">¥ {{ fmtMoney(summary.data.value.formalDemandFee) }}</div><div class="stat-label">正式月需量费合计</div></div>
          </el-col>
          <el-col :span="6">
            <div class="stat"><div class="stat-num">¥ {{ fmtMoney(summary.data.value.energyFee) }}</div><div class="stat-label">电度电费合计</div></div>
          </el-col>
          <el-col :span="6">
            <div class="stat"><div class="stat-num">{{ demandPeakKw ?? '—' }}</div><div class="stat-label">窗口内最大需量（kW）</div></div>
          </el-col>
        </el-row>
        <p class="note">
          口径说明：F1 业务确认（2026-11-06）日账单只收电度费，需量费按月单独结算——「正式月需量费」取月账单
          bill_monthly.demand_fee，仅当站点已配置进线表（energy.billing.demand.meters-by-site）后才非 0；
          需量 kW 曲线来自日账单明细的当日最大需量观测值，老账单无明细时不展示。
        </p>

        <ChartCard
          title="日最大需量"
          subtitle="kW"
          :loading="series.loading.value"
          :error="series.error.value"
          :empty="demandEmpty"
          :option="demandOption"
          height="280px"
          style="margin-top: 8px"
          @retry="reloadAll"
        />
        <ChartCard
          title="日费用趋势"
          subtitle="元"
          :loading="series.loading.value"
          :error="series.error.value"
          :empty="empty"
          :option="feeOption"
          height="280px"
          style="margin-top: 8px"
          @retry="reloadAll"
        />
      </template>
      <el-empty v-else-if="!summary.loading.value" description="选择站点与日期范围后查询" />
    </el-card>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import { usePageData } from '@/composables/usePageData'
import { lineChartBase } from '@/utils/chartTheme'
import { listSites, type Site } from '@/api/site'
import { getDemandSeries, getDemandSummary, type DemandSummary } from '@/api/demand'
import { fmtMoney } from '@/utils/format'

function defaultRange(): [string, string] {
  // end 语义为「不含」：取明天，含今天（账单/遥测数据到昨天，窗口覆盖最近 30 天）
  // 本地日期：toISOString 是 UTC，东八区 0-8 点会整体偏移一天
  const fmt = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const end = new Date(); end.setDate(end.getDate() + 1)
  const start = new Date(); start.setDate(start.getDate() - 29)
  return [fmt(start), fmt(end)]
}

const sites = ref<Site[]>([])
const siteId = ref<number>()
const range = ref<[string, string]>(defaultRange())

watch(siteId, () => {
  // 站点异步加载完成/切换后重查（usePageData 首次执行时 siteId 尚未就绪）
  if (siteId.value) reloadAll()
})

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length && !siteId.value) siteId.value = rows[0].id
  })
  .catch(() => {})

const canLoad = computed(() => !!(siteId.value && range.value?.[0] && range.value?.[1]))

const summary = usePageData<DemandSummary | null>(() => {
  if (!canLoad.value) return Promise.resolve(null)
  return getDemandSummary(siteId.value!, range.value![0], range.value![1])
})

const series = usePageData(() => {
  if (!canLoad.value) return Promise.resolve([])
  return getDemandSeries(siteId.value!, range.value![0], range.value![1])
})

function reloadAll() {
  summary.reload()
  series.reload()
}

const empty = computed(() => !(series.data.value ?? []).length)

// 需量 kW 曲线：老账单无明细（maxDemandKw=null）时该日留空，不编造 0
const demandRows = computed(() => (series.data.value ?? []).filter((r) => r.maxDemandKw != null))
const demandEmpty = computed(() => !demandRows.value.length)
const demandPeakKw = computed(() => {
  const rows = demandRows.value
  return rows.length ? Math.max(...rows.map((r) => r.maxDemandKw as number)).toFixed(1) : null
})

const demandOption = computed(() => {
  const rows = series.data.value ?? []
  return lineChartBase(
    rows.map((r) => r.date.slice(5)),
    [
      { name: '最大需量', type: 'line', smooth: true, symbol: 'none', data: rows.map((r) => r.maxDemandKw), itemStyle: { color: '#f59e0b' } }
    ]
  )
})

const feeOption = computed(() => {
  const rows = series.data.value ?? []
  return lineChartBase(
    rows.map((r) => r.date.slice(5)),
    [
      { name: '需量电费', type: 'line', smooth: true, symbol: 'none', data: rows.map((r) => r.demandFee), itemStyle: { color: '#f59e0b' } },
      { name: '电度电费', type: 'line', smooth: true, symbol: 'none', data: rows.map((r) => r.energyFee), itemStyle: { color: '#3b82f6' } },
      { name: '合计', type: 'line', smooth: true, symbol: 'none', data: rows.map((r) => r.totalFee), areaStyle: { opacity: 0.1 }, itemStyle: { color: '#10b981' } }
    ]
  )
})
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.stat {
  background: var(--bg-page, #f5f7fa);
  border-radius: 8px;
  padding: 16px;
  text-align: center;
}
.stat-num {
  font-size: 24px;
  font-weight: 700;
}
.stat-label {
  color: var(--text-secondary, #909399);
  font-size: 13px;
  margin-top: 4px;
}
.note {
  color: var(--text-secondary, #909399);
  font-size: 12px;
  margin: 10px 0 0;
}
</style>
