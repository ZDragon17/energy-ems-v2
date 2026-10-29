<template>
  <div>
    <el-card shadow="never" style="margin-bottom: 16px">
      <div class="card-head">
        <el-radio-group v-model="mode" @change="onModeChange">
          <el-radio-button value="day">日</el-radio-button>
          <el-radio-button value="month">月</el-radio-button>
        </el-radio-group>
        <el-button type="primary" :icon="Download" @click="onExport">导出月度报表</el-button>
      </div>
      <TrendChart :option="barOption" height="320px" />
    </el-card>

    <el-card shadow="never">
      <template #header>营收明细</template>
      <el-table :data="details" border>
        <el-table-column prop="date" label="日期" width="140" />
        <el-table-column prop="kwh" label="充电量(kWh)">
          <template #default="{ row }">{{ Number(row.kwh).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column prop="elecFee" label="电费(元)">
          <template #default="{ row }">{{ Number(row.elecFee).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column prop="serviceFee" label="服务费(元)">
          <template #default="{ row }">{{ Number(row.serviceFee).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column prop="total" label="合计(元)">
          <template #default="{ row }">{{ Number(row.total).toFixed(2) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Download } from '@element-plus/icons-vue'
import TrendChart from '@/components/TrendChart.vue'
import request from '@/api/request'
import { exportMonthly } from '@/api/billing'

type Mode = 'day' | 'month'

const mode = ref<Mode>('day')

interface Row {
  date: string
  kwh: number
  elecFee: number
  serviceFee: number
  total: number
}

const dayLabels = ref<string[]>([])
const dayValues = ref<number[]>([])

const monthLabels = ref(['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'])
const monthValues = ref<number[]>(new Array(12).fill(0))

const details = ref<Row[]>([])

async function loadRevenue() {
  try {
    const r = await request.get<unknown, {
      list: Row[]
      dayLabels: string[]
      dayValues: number[]
      monthLabels: string[]
      monthValues: number[]
    }>('/dashboard/evcs-revenue', {
      params: { mode: mode.value }
    })
    if (r?.list?.length) details.value = r.list
    if (r?.dayLabels?.length) dayLabels.value = r.dayLabels
    if (r?.dayValues?.length) dayValues.value = r.dayValues
    if (r?.monthLabels?.length) monthLabels.value = r.monthLabels
    if (r?.monthValues?.length) monthValues.value = r.monthValues
  } catch {
    /* 接口异常时图表与明细保持空态 */
  }
}

onMounted(loadRevenue)

function onModeChange() {
  loadRevenue()
}

const barOption = computed(() => ({
  tooltip: { trigger: 'axis' as const, formatter: '{b}: ¥{c}' },
  grid: { left: 60, right: 30, top: 30, bottom: 30 },
  xAxis: { type: 'category' as const, data: mode.value === 'day' ? dayLabels.value : monthLabels.value },
  yAxis: { type: 'value' as const, name: '元' },
  series: [
    {
      type: 'bar' as const,
      data: mode.value === 'day' ? dayValues.value : monthValues.value,
      itemStyle: { color: '#409eff' },
      barWidth: mode.value === 'day' ? 14 : 24
    }
  ]
}))

async function onExport() {
  try {
    const blob = (await exportMonthly()) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `evcs-monthly-${Date.now()}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } catch {
    /* ignore */
  }
}
</script>

<style scoped>
.card-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
</style>
