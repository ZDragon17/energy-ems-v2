<template>
  <div class="strategy-panel">
    <div class="panel-head">
      <span class="panel-title">策略下发</span>
      <el-select
        v-model="deviceId"
        placeholder="选择储能设备"
        style="width: 240px"
      >
        <el-option v-for="d in pcsDevices" :key="d.id" :label="d.name" :value="d.id" />
      </el-select>
    </div>

    <el-row :gutter="16" style="margin-top: 12px">
      <el-col v-for="m in MODES" :key="m.mode" :span="6">
        <el-card
          shadow="hover"
          :class="['mode-card', { active: current === m.mode }]"
          @click="select(m.mode)"
        >
          <div class="mode-icon">
            <el-icon :size="26"><component :is="m.icon" /></el-icon>
          </div>
          <div class="mode-name">{{ m.name }}</div>
          <div class="mode-desc">{{ m.desc }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-descriptions :column="2" border style="margin-top: 12px">
      <el-descriptions-item label="目标设备">{{ currentDeviceName }}</el-descriptions-item>
      <el-descriptions-item label="下发状态">{{ statusText }}</el-descriptions-item>
    </el-descriptions>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { updateStrategy, listDevices, type StrategyMode } from '@/api/device'
import { listProducts } from '@/api/product'

/**
 * 策略下发面板：储能策略页与光储充-储能管理页共用。
 * 修复旧实现写死 deviceId=1 的越权隐患：设备由用户从 PCS 列表中选择。
 */
const MODES: Array<{ mode: StrategyMode; name: string; desc: string; icon: string }> = [
  { mode: 'STANDARD_ARBITRAGE', name: '标准套利', desc: '峰谷价差自动充放电', icon: 'TrendCharts' },
  { mode: 'DEMAND_PROTECTION', name: '需量保护', desc: '削峰填谷，控制最大需量', icon: 'Warning' },
  { mode: 'BACKUP_POWER', name: '备用电源', desc: '市电中断时自动切换', icon: 'Flashlight' },
  { mode: 'CHARGE_FIRST', name: '充电优先', desc: '优先满充，保障备电', icon: 'Battery' }
]

const deviceId = ref<number>()
const pcsDevices = ref<{ id: number; name: string }[]>([])
const current = ref<StrategyMode>('STANDARD_ARBITRAGE')
const statusText = ref('未下发')

onMounted(() => {
  // 设备类型经 productId → 产品模板 category 关联（devices 行本身无 type 字段）
  Promise.all([
    listDevices({ page: 1, pageSize: 500 }),
    listProducts().catch(() => [])
  ])
    .then(([devRes, products]) => {
      const rows = Array.isArray(devRes)
        ? devRes
        : ((devRes as { records?: { id: number; name: string; productId?: number }[] }).records ?? [])
      const pcsProductIds = new Set(
        (products as { id: number; category: string }[])
          .filter((p) => p.category === 'pcs')
          .map((p) => p.id)
      )
      pcsDevices.value = rows
        .filter((d) => d.productId != null && pcsProductIds.has(d.productId))
        .map((d) => ({ id: d.id, name: d.name }))
      if (pcsDevices.value.length) deviceId.value = pcsDevices.value[0].id
    })
    .catch(() => { /* 下拉空态，选卡时提示 */ })
})

const currentDeviceName = computed(
  () => pcsDevices.value.find((d) => d.id === deviceId.value)?.name ?? '未选择'
)

async function select(mode: StrategyMode) {
  if (!deviceId.value) {
    ElMessage.warning('请先选择目标储能设备')
    return
  }
  current.value = mode
  statusText.value = '下发中...'
  try {
    await updateStrategy(deviceId.value, mode)
    statusText.value = '已下发'
    ElMessage.success(`已对「${currentDeviceName.value}」下发「${MODES.find((m) => m.mode === mode)?.name}」`)
  } catch {
    statusText.value = '下发失败'
  }
}
</script>

<style scoped>
.strategy-panel {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  padding: 16px;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.panel-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
}
.mode-card {
  cursor: pointer;
  text-align: center;
  transition: border-color 0.2s;
}
.mode-card.active {
  border-color: var(--brand-600);
}
.mode-icon {
  color: var(--brand-600);
  margin-bottom: 8px;
}
.mode-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 6px;
}
.mode-desc {
  color: var(--text-secondary);
  font-size: 12px;
}
</style>
