<template>
  <div>
    <el-row :gutter="16">
      <el-col :span="10">
        <el-card shadow="never">
          <template #header>储能 SOC</template>
          <TrendChart :option="gaugeOption" height="320px" />
        </el-card>
      </el-col>
      <el-col :span="14">
        <el-card shadow="never">
          <template #header>当日充放电计划</template>
          <el-table :data="plan" border size="small">
            <el-table-column prop="period" label="时段" width="120" />
            <el-table-column prop="chargeKw" label="充电功率(kW)">
              <template #default="{ row }">{{ Number(row.chargeKw).toFixed(2) }}</template>
            </el-table-column>
            <el-table-column prop="dischargeKw" label="放电功率(kW)">
              <template #default="{ row }">{{ Number(row.dischargeKw).toFixed(2) }}</template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>策略模式（复用工商储策略接口）</template>
      <el-row :gutter="16">
        <el-col :span="6" v-for="m in modes" :key="m.mode" @click="select(m.mode)">
          <el-card shadow="hover" :class="['mode-card', { active: current === m.mode }]">
            <div class="mode-name">{{ m.name }}</div>
            <div class="mode-desc">{{ m.desc }}</div>
          </el-card>
        </el-col>
      </el-row>
      <div style="margin-top: 12px; color: #909399; font-size: 13px">{{ statusText }}</div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import TrendChart from '@/components/TrendChart.vue'
import request from '@/api/request'
import { updateStrategy, type StrategyMode } from '@/api/device'

const soc = ref(45)
const plan = ref([
  { period: '00:00-06:00', chargeKw: 100, dischargeKw: 0 },
  { period: '06:00-10:00', chargeKw: 0, dischargeKw: 80 },
  { period: '10:00-14:00', chargeKw: 60, dischargeKw: 0 },
  { period: '14:00-18:00', chargeKw: 0, dischargeKw: 100 },
  { period: '18:00-22:00', chargeKw: 0, dischargeKw: 60 },
  { period: '22:00-24:00', chargeKw: 80, dischargeKw: 0 }
])

const modes = [
  { mode: 'STANDARD_ARBITRAGE' as StrategyMode, name: '标准套利', desc: '峰谷价差自动充放电' },
  { mode: 'DEMAND_PROTECTION' as StrategyMode, name: '需量保护', desc: '削峰填谷，控制最大需量' },
  { mode: 'BACKUP_POWER' as StrategyMode, name: '备用电源', desc: '市电中断时自动切换' },
  { mode: 'CHARGE_FIRST' as StrategyMode, name: '充电优先', desc: '优先满充，保障备电' }
]

const current = ref<StrategyMode>('STANDARD_ARBITRAGE')
const statusText = ref('未下发')

onMounted(async () => {
  try {
    const r = await request.get<unknown, {
      soc: number
      plan: { period: string; chargeKw: number; dischargeKw: number }[]
    }>('/evcs/storage')
    if (r) {
      if (typeof r.soc === 'number') soc.value = r.soc
      if (r.plan?.length) plan.value = r.plan
    }
  } catch {
    /* use mock */
  }
})

const gaugeOption = computed(() => ({
  series: [
    {
      type: 'gauge',
      progress: { show: true },
      detail: { formatter: '{value}%', fontSize: 22 },
      data: [{ value: Number(soc.value.toFixed(2)), name: 'SOC' }]
    }
  ]
}))

async function select(mode: StrategyMode) {
  current.value = mode
  statusText.value = '下发中...'
  try {
    await updateStrategy(1, mode)
    statusText.value = '已下发'
    ElMessage.success(`已切换至「${modes.find((m) => m.mode === mode)?.name}」`)
  } catch {
    statusText.value = '下发失败'
  }
}
</script>

<style scoped>
.mode-card { cursor: pointer; text-align: center; transition: all 0.2s; }
.mode-card.active { border: 2px solid #409eff; }
.mode-name { font-size: 15px; font-weight: 600; margin-bottom: 6px; }
.mode-desc { color: #909399; font-size: 12px; }
</style>
