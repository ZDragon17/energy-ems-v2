<template>
  <div>
    <el-alert
      title="演示数据：当前接口未返回真实充电桩列表，展示为本地模拟数据。"
      type="info"
      :closable="false"
      style="margin-bottom: 16px"
    />
    <el-row :gutter="16">
      <el-col :span="6" v-for="c in chargers" :key="c.id" style="margin-bottom: 16px">
        <el-card shadow="hover" :class="['charger-card', c.status]">
          <div class="head">
            <span class="id">{{ c.code }}</span>
            <el-tag :type="statusTag(c.status)" size="small">{{ statusText(c.status) }}</el-tag>
          </div>
          <div class="row">
            <span class="k">当前功率</span>
            <span class="v">{{ c.powerKw.toFixed(2) }} kW</span>
          </div>
          <div class="row">
            <span class="k">枪 SOC</span>
            <span class="v">{{ c.soc.toFixed(2) }} %</span>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import request from '@/api/request'

type ChargerStatus = 'idle' | 'charging' | 'fault'

interface Charger {
  id: number
  code: string
  status: ChargerStatus
  powerKw: number
  soc: number
}

const mock: Charger[] = Array.from({ length: 8 }, (_, i) => {
  const r = Math.random()
  const status: ChargerStatus = r < 0.4 ? 'idle' : r < 0.9 ? 'charging' : 'fault'
  return {
    id: i + 1,
    code: `CD-${String(i + 1).padStart(2, '0')}`,
    status,
    powerKw: status === 'charging' ? Math.round((20 + Math.random() * 60) * 100) / 100 : 0,
    soc: status === 'charging' ? Math.round((20 + Math.random() * 60) * 100) / 100 : 0
  }
})

const chargers = ref<Charger[]>(mock)

onMounted(async () => {
  try {
    const list = await request.get<unknown, Charger[]>('/devices', {
      params: { category: 'charger' }
    })
    if (Array.isArray(list) && list.length) {
      chargers.value = list.map((d, i) => ({
        id: d.id ?? i + 1,
        code: d.name ?? `CD-${String(i + 1).padStart(2, '0')}`,
        status: (d.status as ChargerStatus) ?? 'idle',
        powerKw: d.powerKw ?? 0,
        soc: d.soc ?? 0
      }))
    }
  } catch {
    /* use mock */
  }
})

function statusText(s: ChargerStatus) {
  return s === 'idle' ? '空闲' : s === 'charging' ? '充电' : '故障'
}
function statusTag(s: ChargerStatus) {
  return s === 'idle' ? 'info' : s === 'charging' ? 'success' : 'danger'
}
</script>

<style scoped>
.charger-card.idle { border-top: 3px solid #909399; }
.charger-card.charging { border-top: 3px solid #67c23a; }
.charger-card.fault { border-top: 3px solid #f56c6c; }
.head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.id { font-weight: 600; font-size: 15px; color: #1f2d3d; }
.row { display: flex; justify-content: space-between; padding: 4px 0; font-size: 13px; }
.k { color: #909399; }
.v { color: #1f2d3d; font-weight: 500; }
</style>
