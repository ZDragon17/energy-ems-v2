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

const dayLabels = ref(Array.from({ length: 24 }, (_, i) => `${String(i).padStart(2, '0')}:00`))
const dayValues = ref([120, 90, 60, 50, 70, 150, 320, 520, 680, 720, 640, 580, 600, 540, 500, 560, 620, 780, 860, 720, 480, 360, 240, 160])

const monthLabels = ref(['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'])
const monthValues = ref([32000, 35000, 31000, 38000, 42000, 46000, 52000, 55000, 48000, 46000, 0, 0])

const details = ref<Row[]>([
  { date: '2026-10-28', kwh: 1280.5, elecFee: 896.35, serviceFee: 384.15, total: 1280.5 },
  { date: '2026-10-27', kwh: 1320.2, elecFee: 924.14, serviceFee: 396.06, total: 1320.2 },
  { date: '2026-10-26', kwh: 1198.8, elecFee: 839.16, serviceFee: 359.64, total: 1198.8 }
])

onMounted(async () => {
  try {
    const r = await request.get<unknown, { list: Row[] }>('/evcs/revenue', {
      params: { mode: mode.value }
    })
    if (r?.list?.length) details.value = r.list
  } catch {
    /* use mock */
  }
})

function onModeChange() {
  onMountedLoad()
}

async function onMountedLoad() {
  try {
    const r = await request.get<unknown, { list: Row[] }>('/evcs/revenue', {
      params: { mode: mode.value }
    })
    if (r?.list?.length) details.value = r.list
  } catch {
    /* use mock */
  }
}

const barOption = computed(() => ({
  tooltip: { trigger: 'axis', formatter: '{b}: ¥{c}' },
  grid: { left: 60, right: 30, top: 30, bottom: 30 },
  xAxis: { type: 'category', data: mode.value === 'day' ? dayLabels.value : monthLabels.value },
  yAxis: { type: 'value', name: '元' },
  series: [
    {
      type: 'bar',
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
