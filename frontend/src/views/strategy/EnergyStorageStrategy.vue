<template>
  <div>
    <el-alert
      title="点击模式卡片即可下发策略至储能设备"
      type="info"
      :closable="false"
      style="margin-bottom: 16px"
    />
    <el-row :gutter="16">
      <el-col :span="6" v-for="m in modes" :key="m.mode" @click="select(m.mode)">
        <el-card shadow="hover" :class="['mode-card', { active: current === m.mode }]">
          <div class="mode-icon">
            <el-icon :size="28">
              <component :is="m.icon" />
            </el-icon>
          </div>
          <div class="mode-name">{{ m.name }}</div>
          <div class="mode-desc">{{ m.desc }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>当前策略</template>
      <el-descriptions :column="2" border>
        <el-descriptions-item label="模式">{{ currentModeName }}</el-descriptions-item>
        <el-descriptions-item label="下发状态">{{ statusText }}</el-descriptions-item>
      </el-descriptions>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { updateStrategy, type StrategyMode } from '@/api/device'

const modes = [
  { mode: 'STANDARD_ARBITRAGE' as StrategyMode, name: '标准套利', desc: '峰谷价差自动充放电', icon: 'TrendCharts' },
  { mode: 'DEMAND_PROTECTION' as StrategyMode, name: '需量保护', desc: '削峰填谷，控制最大需量', icon: 'Warning' },
  { mode: 'BACKUP_POWER' as StrategyMode, name: '备用电源', desc: '市电中断时自动切换', icon: 'Flashpoint' },
  { mode: 'CHARGE_FIRST' as StrategyMode, name: '充电优先', desc: '优先满充，保障备电', icon: 'Battery' }
]

const current = ref<StrategyMode>('STANDARD_ARBITRAGE')
const statusText = ref('未下发')

const currentModeName = computed(() => modes.find((m) => m.mode === current.value)?.name || '')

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
.mode-card {
  cursor: pointer;
  text-align: center;
  transition: all 0.2s;
}
.mode-card.active {
  border: 2px solid #409eff;
}
.mode-icon {
  color: #409eff;
  margin-bottom: 8px;
}
.mode-name {
  font-size: 16px;
  font-weight: 600;
  margin-bottom: 6px;
}
.mode-desc {
  color: #909399;
  font-size: 12px;
}
</style>
