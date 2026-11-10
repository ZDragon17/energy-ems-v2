<template>
  <PageContainer>
    <template #title>能耗分析</template>
    <template #description>站点用电排名与电量构成 · 支持近 7/30 天切换</template>

    <el-row :gutter="16">
      <el-col :span="14">
        <ChartCard title="各站点用电排名" subtitle="kWh" :loading="ranking.loading.value" :error="ranking.error.value" :empty="rankingEmpty" :option="barOption" height="380px" @retry="ranking.reload">
          <template #extra>
            <el-radio-group v-model="days" size="small" @change="ranking.reload">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
          </template>
        </ChartCard>
      </el-col>
      <el-col :span="10">
        <ChartCard title="峰平谷电量构成" subtitle="kWh" :loading="composition.loading.value" :error="composition.error.value" :empty="compositionEmpty" :option="pieOption" height="380px" @retry="composition.reload" />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="24">
        <ChartCard title="近 24 小时功率曲线" subtitle="kW" :loading="curve.loading.value" :error="curve.error.value" :empty="curveAllZero" :option="lineOption" height="320px" @retry="curve.reload" />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="24">
        <ComputedPointCard />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="12">
        <PvForecastCard />
      </el-col>
      <el-col :span="12">
        <LoadForecastCard />
      </el-col>
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="24">
        <ForecastAccuracyCard />
      </el-col>
    </el-row>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import { usePageData } from '@/composables/usePageData'
import { barChartBase, lineChartBase, pieChartBase } from '@/utils/chartTheme'
import request from '@/api/request'
import { getEnergyComposition, getPowerCurve } from '@/api/revenue'
import type { PowerCurve, PieItem } from '@/api/revenue'
import PvForecastCard from '@/components/ai/PvForecastCard.vue'
import LoadForecastCard from '@/components/ai/LoadForecastCard.vue'
import ForecastAccuracyCard from '@/components/ai/ForecastAccuracyCard.vue'
import ComputedPointCard from '@/components/ComputedPointCard.vue'

interface RankItem {
  name: string
  value: number
}

const days = ref(7)

/** ranking 依赖 days 参数；@change 在 model 更新后触发，显式 reload 即可（勿再加 watch 造成双发） */
const ranking = usePageData<RankItem[]>(() =>
  request.get<unknown, RankItem[]>('/dashboard/energy-ranking', { params: { days: days.value } })
)

const composition = usePageData<PieItem[]>(() => getEnergyComposition())
const curve = usePageData<PowerCurve>(() => getPowerCurve())

const rankingEmpty = computed(() => !(ranking.data.value ?? []).some((d) => d.value > 0))
const compositionEmpty = computed(() => !(composition.data.value ?? []).some((d) => d.value > 0))
const curveAllZero = computed(() => {
  const pc = curve.data.value
  if (!pc?.hours?.length) return true
  return !pc.load.some((v) => v !== 0) && !pc.pv.some((v) => v !== 0) && !pc.grid.some((v) => v !== 0)
})

const barOption = computed(() =>
  barChartBase(
    (ranking.data.value ?? []).map((d) => d.name),
    (ranking.data.value ?? []).map((d) => d.value),
    { name: '用电量', unit: ' kWh', labelInterval: 0 }
  )
)

const pieOption = computed(() => pieChartBase(composition.data.value ?? [], ' kWh'))

const lineOption = computed(() =>
  lineChartBase(curve.data.value?.hours ?? [], [
    {
      name: '负荷',
      type: 'line',
      smooth: true,
      symbol: 'none',
      data: curve.data.value?.load ?? [],
      areaStyle: { opacity: 0.12 }
    },
    { name: '光伏', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.pv ?? [] },
    { name: '电网', type: 'line', smooth: true, symbol: 'none', data: curve.data.value?.grid ?? [] }
  ])
)
</script>
