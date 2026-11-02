<template>
  <div class="bs-viewport">
    <div class="bigscreen" :style="{ transform: `scale(${scale})` }">
      <header class="bs-header">
        <div class="bs-side left">
          <span class="bs-chip">{{ alertCount }} 活动告警</span>
        </div>
        <h1 class="bs-title">{{ systemName }}</h1>
        <div class="bs-side right">
          <span class="bs-time">{{ now }}</span>
        </div>
      </header>

      <main class="bs-body">
        <!-- 左列：功率曲线 + 峰平谷 -->
        <section class="bs-col">
          <div class="bs-card grow">
            <h3>实时功率 <small>kW · 最近 24 小时</small></h3>
            <div ref="powerChartRef" class="chart" />
          </div>
          <div class="bs-card grow">
            <h3>峰平谷电量构成 <small>kWh</small></h3>
            <div ref="touChartRef" class="chart" />
          </div>
        </section>

        <!-- 中列：两个仪表 + 收益 -->
        <section class="bs-col">
          <div class="bs-card grow">
            <h3>储能 SOC</h3>
            <div ref="socChartRef" class="chart" />
          </div>
          <div class="bs-card grow">
            <h3>变压器负荷</h3>
            <div ref="loadChartRef" class="chart" />
          </div>
          <div class="bs-card kpi-card">
            <h3>今日收益</h3>
            <div class="big-num">¥ {{ todayRevenue }}</div>
            <div class="kpi-sub">今日充电量 {{ todayChargeKwh }} kWh</div>
          </div>
        </section>

        <!-- 右列：告警 + 排行 -->
        <section class="bs-col">
          <div class="bs-card grow">
            <h3>实时告警</h3>
            <ul class="alert-list">
              <li v-for="a in alerts" :key="a.id" :class="'level-' + a.level">
                <span class="alert-time">{{ a.time }}</span>{{ a.message }}
              </li>
              <li v-if="!alerts.length" class="level-info empty-row">暂无活动告警</li>
            </ul>
          </div>
          <div class="bs-card grow">
            <h3>站点收益排行 <small>近 7 天</small></h3>
            <div ref="rankChartRef" class="chart" />
          </div>
        </section>
      </main>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import echarts from '@/utils/echarts'
import type { EChartsOption } from 'echarts'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import { getPublicWhiteLabel } from '@/api/site'
import request from '@/api/request'
import { useAppStore } from '@/stores/app'
import { usePolling } from '@/composables/usePageData'

/**
 * 数据大屏：固定 1920×1080 设计稿等比缩放（消灭滚动条/溢出），
 * 独立暗色风格不随主题切换。60s 轮询（页面隐藏自动暂停）。
 */

const DESIGN_W = 1920
const DESIGN_H = 1080

const appStore = useAppStore()
/** 默认标题用全局白标 systemName；公开接口拉到配置后再覆盖 */
const systemName = computed(() => appStore.systemName)
const now = ref('')
const todayRevenue = ref('0.00')
const todayChargeKwh = ref('0.00')

interface AlertRow {
  id: number
  level: string
  time: string
  message: string
}
const alerts = ref<AlertRow[]>([])
/** 活动告警总数（分页 total），与展示条数解耦 */
const totalCount = ref(0)
const alertCount = computed(() => totalCount.value)

const powerChartRef = ref<HTMLElement>()
const socChartRef = ref<HTMLElement>()
const loadChartRef = ref<HTMLElement>()
const rankChartRef = ref<HTMLElement>()
const touChartRef = ref<HTMLElement>()

let powerChart: echarts.ECharts | null = null
let socChart: echarts.ECharts | null = null
let loadChart: echarts.ECharts | null = null
let rankChart: echarts.ECharts | null = null
let touChart: echarts.ECharts | null = null
let clockTimer: number | undefined

/** 等比缩放：取宽高比中较小者，居中显示 */
const scale = ref(1)
function fitScale() {
  scale.value = Math.min(window.innerWidth / DESIGN_W, window.innerHeight / DESIGN_H)
}

const tick = () => {
  now.value = new Date().toLocaleString('zh-CN', { hour12: false })
}

const bsText = '#9fc5f8'
const bsAxis = '#2a4a75'

const powerOption = (hours: string[], load: number[], pv: number[]): EChartsOption => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'axis' },
  legend: { data: ['负荷', '光伏'], textStyle: { color: bsText }, top: 0, right: 10 },
  grid: { left: 48, right: 20, top: 30, bottom: 26 },
  xAxis: { type: 'category', data: hours, axisLabel: { color: bsText }, axisLine: { lineStyle: { color: bsAxis } } },
  yAxis: {
    type: 'value',
    axisLabel: { color: bsText },
    splitLine: { lineStyle: { color: bsAxis, type: 'dashed' } }
  },
  series: [
    { name: '负荷', data: load, type: 'line', smooth: true, symbol: 'none', areaStyle: { opacity: 0.25 }, lineStyle: { color: '#4fc3f7' }, itemStyle: { color: '#4fc3f7' } },
    { name: '光伏', data: pv, type: 'line', smooth: true, symbol: 'none', lineStyle: { color: '#ffd54f' }, itemStyle: { color: '#ffd54f' } }
  ]
})

/** 仪表盘：隐藏刻度数字（旧版刻度互相重叠成乱码），只留进度弧 + 中心值。
 * max 动态取整百上限（超 100% 不再静默截断）；超载时进度弧变红。
 * value 为 null（后端离线无数据）时显示"--"且不画进度弧，不伪装成 0%。 */
const gaugeOption = (value: number | null, color: string): EChartsOption => ({
  backgroundColor: 'transparent',
  series: [
    {
      type: 'gauge',
      startAngle: 210,
      endAngle: -30,
      min: 0,
      max: value == null ? 100 : Math.max(100, Math.ceil(value / 100) * 100),
      radius: '95%',
      center: ['50%', '58%'],
      axisLine: { lineStyle: { width: 14, color: [[1, bsAxis]] } },
      axisTick: { show: false },
      splitLine: { show: false },
      axisLabel: { show: false },
      pointer: { show: false },
      // progress 必须恒为 show:true：由 false 合并更新为 true 会触发 ECharts gauge
      // _renderPointer 读取旧数据 undefined 报错；无数据时改用透明色隐藏进度弧
      progress: { show: true, width: 14, itemStyle: { color: value == null ? 'transparent' : color } },
      detail: {
        valueAnimation: value != null,
        offsetCenter: [0, 0],
        formatter: value == null ? '--' : '{value}%',
        fontSize: 30,
        fontWeight: 700,
        color: '#e3f2fd'
      },
      data: [{ value: Math.max(0, value ?? 0), itemStyle: { color: value != null && value > 100 ? '#ef5350' : color } }]
    }
  ]
})

const rankOption = (names: string[], values: number[]): EChartsOption => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'axis', formatter: '{b}: ¥{c}' },
  grid: { left: 130, right: 40, top: 8, bottom: 8, containLabel: false },
  xAxis: { type: 'value', show: false },
  yAxis: {
    type: 'category',
    inverse: true,
    data: names,
    axisLabel: { color: bsText, width: 120, overflow: 'truncate' },
    axisLine: { show: false },
    axisTick: { show: false }
  },
  series: [
    {
      type: 'bar',
      data: values,
      barWidth: 16,
      itemStyle: { color: '#4fc3f7', borderRadius: [0, 8, 8, 0] },
      label: { show: true, position: 'right', color: '#ffd54f', formatter: (p: { value?: unknown }) => `¥${Number(p.value ?? 0).toLocaleString('zh-CN')}` }
    }
  ]
})

const touOption = (data: { name: string; value: number }[]): EChartsOption => ({
  backgroundColor: 'transparent',
  color: ['#3b82f6', '#4ade80', '#fbbf24'],
  tooltip: { trigger: 'item', formatter: '{b}: {c} kWh ({d}%)' },
  legend: { bottom: 0, textStyle: { color: bsText } },
  series: [
    {
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '44%'],
      label: { show: false },
      // 零值切片过滤：0% 的段不再占图例/标签
      data: data.filter((d) => d.value > 0)
    }
  ]
})

async function loadAlerts() {
  try {
    const r = await request.get<unknown, { records?: Record<string, unknown>[]; list?: Record<string, unknown>[]; total?: number }>(
      '/alert/records', { params: { status: 'active', page: 1, size: 10 } })
    // 头部计数用分页 total（活动告警总数），列表仍只展示前 10 条
    const rows = r?.records || r?.list || []
    totalCount.value = typeof r?.total === 'number' ? r.total : rows.length
    alerts.value = rows.slice(0, 10).map((a, i) => ({
      id: Number(a.id ?? i),
      level: String(a.level ?? 'info'),
      time: String(a.occurTime ?? '').slice(5, 16).replace('T', ' '),
      message: String(a.message ?? '')
    }))
  } catch {
    /* 告警拉取失败保持空态 */
  }
}

async function loadData() {
  const [overview, curve, composition, ranking] = await Promise.allSettled([
    getOverview(),
    getPowerCurve(),
    getEnergyComposition(),
    request.get<unknown, { name: string; value: number }[]>('/dashboard/site-revenue-ranking', { params: { days: 7 } })
  ])
  if (overview.status === 'fulfilled' && overview.value) {
    const o = overview.value
    todayRevenue.value = Number(o.todayRevenue ?? 0).toLocaleString('zh-CN', {
      minimumFractionDigits: 2, maximumFractionDigits: 2
    })
    todayChargeKwh.value = Number(o.todayChargeKwh ?? 0).toFixed(2)
    // soc/transformerLoadPct 离线时后端返回 null：仪表显示"--"，不伪装成 0%
    socChart?.setOption(gaugeOption(o.soc == null ? null : Number(o.soc), '#4ade80'))
    // 变压器负荷：传入原始值，gaugeOption 内部处理超 100% 变红与动态 max
    loadChart?.setOption(gaugeOption(o.transformerLoadPct == null ? null : Number(o.transformerLoadPct), '#fbbf24'))
  }
  if (curve.status === 'fulfilled' && curve.value?.load?.length) {
    const hours = curve.value.hours?.length
      ? curve.value.hours
      : Array.from({ length: 24 }, (_, i) => `${i}:00`)
    powerChart?.setOption(powerOption(hours, curve.value.load, curve.value.pv ?? []))
  }
  if (composition.status === 'fulfilled' && composition.value?.length) {
    touChart?.setOption(touOption(composition.value))
  }
  if (ranking.status === 'fulfilled' && Array.isArray(ranking.value)) {
    rankChart?.setOption(rankOption(
      ranking.value.map((i) => i.name),
      ranking.value.map((i) => i.value)
    ))
  }
  await loadAlerts()
}

onMounted(() => {
  tick()
  clockTimer = window.setInterval(tick, 1000)
  fitScale()
  window.addEventListener('resize', fitScale)

  const mk = (el: HTMLElement | undefined, option: EChartsOption): echarts.ECharts | null => {
    if (!el) return null
    const c = echarts.init(el, 'dark')
    c.setOption(option)
    return c
  }
  powerChart = mk(powerChartRef.value, powerOption(
    Array.from({ length: 24 }, (_, i) => `${i}:00`), new Array(24).fill(0), new Array(24).fill(0)
  ))
  socChart = mk(socChartRef.value, gaugeOption(null, '#4ade80'))
  loadChart = mk(loadChartRef.value, gaugeOption(null, '#fbbf24'))
  rankChart = mk(rankChartRef.value, rankOption([], []))
  touChart = mk(touChartRef.value, touOption([]))

  getPublicWhiteLabel()
    .then((w) => { appStore.systemName = w?.systemName || appStore.systemName })
    .catch(() => { /* 用默认标题 */ })

  void loadData()
})

// 轮询注册保持在 setup 顶层（Vue 生命周期钩子须同步注册，嵌套在 onMounted 内属脆弱写法）
usePolling(() => void loadData(), 60_000)

onBeforeUnmount(() => {
  window.clearInterval(clockTimer)
  window.removeEventListener('resize', fitScale)
  ;[powerChart, socChart, loadChart, rankChart, touChart].forEach((c) => c?.dispose())
})
</script>

<style scoped>
.bs-viewport {
  width: 100vw;
  height: 100vh;
  overflow: hidden;
  background: #050d1a;
  display: flex;
  align-items: center;
  justify-content: center;
}
.bigscreen {
  width: 1920px;
  height: 1080px;
  flex-shrink: 0;
  transform-origin: center center;
  background: radial-gradient(ellipse at center, #0d2240 0%, #050d1a 100%);
  color: #cfe6ff;
  display: flex;
  flex-direction: column;
  padding: 20px 24px;
}
.bs-header {
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  align-items: center;
  height: 64px;
  border-bottom: 1px solid #1e3a5f;
}
.bs-side { display: flex; align-items: center; }
.bs-side.right { justify-content: flex-end; }
.bs-title {
  margin: 0;
  font-size: 30px;
  font-weight: 600;
  color: #4fc3f7;
  letter-spacing: 6px;
  text-align: center;
}
.bs-chip {
  font-size: 14px;
  color: #ffb4a9;
  border: 1px solid #7a2f28;
  border-radius: 12px;
  padding: 4px 14px;
  background: rgb(122 47 40 / 25%);
}
.bs-time { font-size: 16px; color: #90caf9; font-variant-numeric: tabular-nums; }
.bs-body {
  flex: 1;
  display: grid;
  grid-template-columns: 1fr 1fr 1fr;
  gap: 16px;
  padding: 16px 0 0;
  min-height: 0;
}
.bs-col { display: flex; flex-direction: column; gap: 16px; min-height: 0; }
.bs-card {
  background: rgb(30 58 95 / 35%);
  border: 1px solid #1e3a5f;
  border-radius: 8px;
  padding: 14px 16px;
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.bs-card.grow { flex: 1; }
.bs-card h3 {
  margin: 0 0 8px;
  font-size: 15px;
  color: #90caf9;
  font-weight: 500;
}
.bs-card h3 small { font-size: 12px; color: #5a7ea6; margin-left: 6px; }
.chart { flex: 1; min-height: 0; }
.kpi-card { flex: 0 0 170px; justify-content: center; text-align: center; }
.big-num { font-size: 44px; color: #ffd54f; font-weight: 700; font-variant-numeric: tabular-nums; }
.kpi-sub { margin-top: 6px; font-size: 13px; color: #90caf9; }
.alert-list { list-style: none; padding: 0; margin: 0; overflow-y: auto; flex: 1; }
.alert-list li { padding: 7px 4px; border-bottom: 1px dashed #1e3a5f; font-size: 14px; line-height: 1.5; }
.alert-time { color: #5a7ea6; margin-right: 8px; font-variant-numeric: tabular-nums; }
.level-urgent { color: #ef5350; }
.level-important { color: #ffa726; }
.level-info { color: #4fc3f7; }
.empty-row { color: #5a7ea6; }
</style>
