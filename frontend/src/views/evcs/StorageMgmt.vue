<template>
  <PageContainer>
    <template #title>储能管理</template>
    <template #description>光储充一体站的 SOC 监视与充放电计划</template>

    <el-row :gutter="16">
      <el-col :span="10">
        <ChartCard title="储能 SOC" :loading="storage.loading.value" :error="storage.error.value" :option="gaugeOption" height="300px" @retry="storage.reload">
          <!-- 后端 socStale=true：设备离线/读数过旧，soc 为 null，仪表盘会显示 0%，须提示不是真 0 -->
          <template v-if="storage.data.value?.socStale" #extra>
            <span class="stale-tip">读数过旧（设备离线或长期无上报），当前展示 0% 非真实 SOC</span>
          </template>
        </ChartCard>
      </el-col>
      <el-col :span="14">
        <ChartCard title="今日充放电计划" subtitle="kW" :loading="storage.loading.value" :error="storage.error.value" :empty="planEmpty" :option="planOption" height="300px" @retry="storage.reload" />
      </el-col>
    </el-row>

    <div style="margin-top: 16px">
      <StrategyPanel />
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import StrategyPanel from '@/components/StrategyPanel.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase, chartPalette, chartSplitLine, chartAxisLabel } from '@/utils/chartTheme'

/** ECharts option 是 JS 对象吃不到 CSS 变量，按 chartTheme 同款机制现读 token（复审意见：禁写死 hex） */
function cssVar(name: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim()
}
import request from '@/api/request'

interface StorageData {
  soc: number | null
  /** true=最新 SOC 读数超出新鲜窗口（设备离线/长期无上报），soc 已回退 null */
  socStale?: boolean
  plan: { period: string; chargeKw: number; dischargeKw: number }[]
}

const storage = usePageData<StorageData>(() =>
  request.get<unknown, StorageData>('/dashboard/evcs-storage')
)

const planEmpty = computed(() => {
  const plan = storage.data.value?.plan ?? []
  return !plan.some((p) => p.chargeKw !== 0 || p.dischargeKw !== 0)
})

const gaugeOption = computed(() => {
  const stale = storage.data.value?.socStale === true
  const value = stale ? null : Number((storage.data.value?.soc ?? 0).toFixed(2))
  // 进度弧样式与数据大屏一致：隐藏指针/刻度，轨道用 border-base，进度用品牌色
  return {
    series: [
      {
        type: 'gauge' as const,
        startAngle: 210,
        endAngle: -30,
        min: 0,
        max: 100,
        radius: '95%',
        center: ['50%', '58%'],
        axisLine: {
          lineStyle: { width: 14, color: [[1, chartSplitLine().lineStyle.color]] as [number, string][] }
        },
        axisTick: { show: false },
        splitLine: { show: false },
        axisLabel: { show: false },
        pointer: { show: false },
        progress: {
          show: true,
          width: 14,
          roundCap: true,
          itemStyle: { color: stale ? 'transparent' : chartPalette()[0] }
        },
        detail: {
          offsetCenter: [0, '-2%'],
          formatter: stale ? '数据过旧' : '{value}%',
          fontSize: stale ? 16 : 30,
          fontWeight: 650,
          color: stale ? cssVar('--warning-text') : chartAxisLabel()
        },
        data: [{ value: value ?? 0, name: 'SOC' }]
      }
    ]
  }
})

const planOption = computed(() =>
  barChartBase(
    (storage.data.value?.plan ?? []).map((p) => p.period),
    (storage.data.value?.plan ?? []).map((p) => p.chargeKw - p.dischargeKw),
    { name: '净功率', unit: ' kW' }
  )
)
</script>

<style scoped>
.stale-tip {
  font-size: 12px;
  color: var(--warning, #d97706);
}
</style>
