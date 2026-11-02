<template>
  <PageContainer>
    <template #title>光储充营收</template>
    <template #description>充电营收日/月维度统计与明细</template>
    <ChartCard :title="mode === 'day' ? '日营收走势' : '月营收走势'" :subtitle="mode === 'day' ? '分时充电功率（kW）' : '营收（元）'" :loading="revenue.loading.value" :error="revenue.error.value" :empty="trendEmpty" :option="barOption" height="320px" @retry="reload">
      <template #extra>
        <el-radio-group v-model="mode" size="small">
          <el-radio-button value="day">日</el-radio-button>
          <el-radio-button value="month">月</el-radio-button>
        </el-radio-group>
      </template>
    </ChartCard>

    <div style="margin-top: 16px">
      <ProTable :loader="loadDetails" ref="detailTable">
        <el-table-column prop="date" label="日期" width="140" />
        <el-table-column label="充电量(kWh)" width="130">
          <template #default="{ row }">{{ fmtNum(row.kwh) }}</template>
        </el-table-column>
        <el-table-column label="电费(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.elecFee) }}</template>
        </el-table-column>
        <el-table-column label="服务费(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.serviceFee) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.total) }}</template>
        </el-table-column>
      </ProTable>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import ProTable from '@/components/ProTable.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase } from '@/utils/chartTheme'
import { fmtMoney, fmtNum } from '@/utils/format'
import request from '@/api/request'

type Mode = 'day' | 'month'

interface EvcsRevenueData {
  list: { date: string; kwh: number; elecFee: number; serviceFee: number; total: number }[]
  dayLabels: string[]
  dayValues: number[]
  monthLabels: string[]
  monthValues: number[]
}

const mode = ref<Mode>('day')
const detailTable = ref<InstanceType<typeof ProTable>>()

const revenue = usePageData<EvcsRevenueData>(() =>
  request.get<unknown, EvcsRevenueData>('/dashboard/evcs-revenue', { params: { mode: mode.value } })
)

function reload() {
  void revenue.reload()
  detailTable.value?.refresh()
}

// 首屏由 ProTable 自身 onMounted 加载（曾误设 immediate=false 且无人触发，首屏明细恒为空）；
// mode 变化时明细跟随重拉由这里驱动
watch(mode, reload)

const trendEmpty = computed(() =>
  mode.value === 'day'
    ? !(revenue.data.value?.dayValues ?? []).some((v) => v !== 0)
    : !(revenue.data.value?.monthValues ?? []).some((v) => v !== 0)
)

const barOption = computed(() =>
  mode.value === 'day'
    ? barChartBase(revenue.data.value?.dayLabels ?? [], revenue.data.value?.dayValues ?? [], { name: '充电功率', unit: ' kW' })
    : barChartBase(revenue.data.value?.monthLabels ?? [], revenue.data.value?.monthValues ?? [], { name: '营收', unit: ' 元' })
)

/** 明细独立拉取（避免与走势图共用缓存产生 mode 切换竞态） */
async function loadDetails(params: { page: number; size: number }) {
  const r = await request.get<unknown, EvcsRevenueData>('/dashboard/evcs-revenue', {
    params: { mode: mode.value }
  })
  const rows = r?.list ?? []
  const from = (params.page - 1) * params.size
  return { records: rows.slice(from, from + params.size), total: rows.length }
}
</script>
