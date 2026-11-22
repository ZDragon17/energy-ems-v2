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
        <!-- 卡片 = 看板配置（published 布局，无配置回退内置）；内置类型与图表实例一一对应，
             cptrend 卡为虚拟点位趋势（动态数量） -->
        <div
          v-for="card in cards"
          :key="card.id"
          class="bs-card bs-abs"
          :class="{ 'kpi-card': card.type === 'kpi' }"
          :style="posStyle(card)"
        >
          <template v-if="card.type === 'power-curve'">
            <h3>{{ card.title }} <small>kW · 最近 24 小时</small></h3>
            <div :ref="setChartEl('power')" class="chart" />
          </template>
          <template v-else-if="card.type === 'composition'">
            <h3>{{ card.title }} <small>kWh</small></h3>
            <div :ref="setChartEl('tou')" class="chart" />
          </template>
          <template v-else-if="card.type === 'soc'">
            <h3>{{ card.title }}</h3>
            <div :ref="setChartEl('soc')" class="chart" />
          </template>
          <template v-else-if="card.type === 'load'">
            <h3>{{ card.title }}</h3>
            <div :ref="setChartEl('load')" class="chart" />
          </template>
          <template v-else-if="card.type === 'kpi'">
            <h3>{{ card.title }}</h3>
            <div class="big-num">{{ todayRevenue === '--' ? '--' : '¥ ' + todayRevenue }}</div>
            <div class="kpi-sub">今日充电量 {{ todayChargeKwh }} kWh</div>
          </template>
          <template v-else-if="card.type === 'alerts'">
            <h3>{{ card.title }}</h3>
            <ul class="alert-list">
              <li v-for="a in alerts" :key="a.id" :class="'level-' + a.level">
                <span class="alert-time">{{ a.time }}</span>{{ a.message }}
              </li>
              <li v-if="!alerts.length" class="level-info empty-row">暂无活动告警</li>
            </ul>
          </template>
          <template v-else-if="card.type === 'ranking'">
            <h3>{{ card.title }} <small>近 7 天</small></h3>
            <div :ref="setChartEl('rank')" class="chart" />
          </template>
          <template v-else-if="card.type === 'cptrend'">
            <h3>{{ card.title }} <small>虚拟点位</small></h3>
            <CptTrendCard :card="card" />
          </template>
        </div>
      </main>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { subscribeRealtime } from '@/api/realtime'
import echarts from '@/utils/echarts'
import type { EChartsOption } from 'echarts'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import { getDefaultDashboard, parseLayout, type DashCard } from '@/api/dashboardConfig'
import CptTrendCard from '@/components/CptTrendCard.vue'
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
const router = useRouter()
/** 标题用当前会话白标 systemName（登录后读私有白标，租户品牌；匿名仅登录页用公共白标） */
const systemName = computed(() => appStore.systemName)
const now = ref('')
// 初始 '--'：接口失败/首帧未返回时显示无数据，不把「当日零收益」伪装出来（与 SOC 仪表 null→'--' 同口径）
const todayRevenue = ref('--')
const todayChargeKwh = ref('--')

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

// ---- 看板卡片（published 布局驱动；无配置回退内置三列） ----
/** 内置兜底布局：与 V31 种子一致（后端不可用/未发布时大屏不空） */
const BUILTIN_CARDS: DashCard[] = [
  { id: 'c1', type: 'power-curve', title: '实时功率', x: 24, y: 96, w: 600, h: 430 },
  { id: 'c2', type: 'composition', title: '峰平谷电量构成', x: 24, y: 550, w: 600, h: 460 },
  { id: 'c3', type: 'soc', title: '储能 SOC', x: 648, y: 96, w: 600, h: 270 },
  { id: 'c4', type: 'load', title: '变压器负荷', x: 648, y: 390, w: 600, h: 270 },
  { id: 'c5', type: 'kpi', title: '今日收益', x: 648, y: 684, w: 600, h: 326 },
  { id: 'c6', type: 'alerts', title: '实时告警', x: 1272, y: 96, w: 624, h: 430 },
  { id: 'c7', type: 'ranking', title: '站点收益排行', x: 1272, y: 550, w: 624, h: 460 }
]
const cards = ref<DashCard[]>(BUILTIN_CARDS)
function posStyle(card: DashCard) {
  return {
    position: 'absolute' as const,
    left: `${card.x}px`,
    top: `${card.y}px`,
    width: `${card.w}px`,
    height: `${card.h}px`
  }
}

// 函数式 ref：v-for 内按类型收集图表挂载点（同类型卡片仅一张，由后端布局校验保证）
const chartEls: Record<string, HTMLElement | null> = {}
function setChartEl(key: string) {
  return (el: unknown) => {
    chartEls[key] = (el as HTMLElement) || null
  }
}

let chartsInited = false
async function initCharts() {
  const mk = (key: string, option: EChartsOption): echarts.ECharts | null => {
    const el = chartEls[key]
    if (!el) {
      return null
    }
    const c = echarts.init(el, 'dark')
    c.setOption(option)
    return c
  }
  // 重复初始化前先释放旧实例（卡片布局变更会重建 DOM）
  ;[powerChart, socChart, loadChart, rankChart, touChart].forEach((c) => c?.dispose())
  powerChart = mk('power', powerOption(
    Array.from({ length: 24 }, (_, i) => `${i}:00`), new Array(24).fill(0), new Array(24).fill(0)
  ))
  socChart = mk('soc', gaugeOption(null, '#4ade80'))
  loadChart = mk('load', gaugeOption(null, '#fbbf24'))
  rankChart = mk('rank', rankOption([], []))
  touChart = mk('tou', touOption([]))
  chartsInited = true
  // 图表实例重建后立即回填最新数据（旧值随 dispose 丢失）
  await loadData()
  await loadAlerts()
}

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

// 复审 R5-P2g：防重入——4 接口总耗时超 5s 节流窗时不再并发第二组（setOption 乱序覆盖）
let loadInFlight = false

async function loadData() {
  if (loadInFlight) return
  loadInFlight = true
  try {
    await doLoadData()
  } finally {
    loadInFlight = false
  }
}

async function doLoadData() {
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

// Esc 退出大屏（投屏惯例：全屏页 Esc = 返回上一页）；大屏页无 header/返回按钮，
// 键盘是唯一逃生口（R29 实测发现）
function onEsc(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    void router.back()
  }
}

onMounted(() => {
  tick()
  clockTimer = window.setInterval(tick, 1000)
  fitScale()
  window.addEventListener('resize', onResize)
  window.addEventListener('keydown', onEsc)

  // 大屏路由需登录，白标走 store：已登录读私有（会话租户品牌），竞态/空字段由 store 统一处理
  void appStore.loadWhiteLabel()

  // 先按兜底布局初始化，再取发布布局覆盖（配置变更重建图表）
  void initCharts()
  getDefaultDashboard()
    .then((config) => {
      const layout = parseLayout(config)
      if (layout) {
        cards.value = layout.cards
      }
    })
    .catch(() => { /* 回退内置布局 */ })
})

// 布局变化（发布更新/配置加载完成）→ 重建图表实例并回填数据
watch(cards, () => {
  void nextTick(() => {
    void initCharts()
  })
})

// 轮询注册保持在 setup 顶层（Vue 生命周期钩子须同步注册，嵌套在 onMounted 内属脆弱写法）
usePolling(() => void loadData(), 60_000)

// 常驻大屏不刷新页面也要吃到发布更新（R95）：随数据轮询同频复核发布布局，
// 与当前 cards 序列化一致时不动（避免每分钟无谓重建图表实例）
async function refreshLayout() {
  try {
    const config = await getDefaultDashboard()
    const layout = parseLayout(config)
    if (layout && JSON.stringify(layout.cards) !== JSON.stringify(cards.value)) {
      cards.value = layout.cards
    }
  } catch {
    /* 布局复核失败保持现状，下一轮再试 */
  }
}
usePolling(() => void refreshLayout(), 60_000)
// SSE 实时刷新信号（遥测冲刷 ≥1s 一次）：推到即重拉，轮询保留为断线降级。
// 复审 PF-04：tick 节流到 ≥5s——原每 tick 全量重拉 5 接口（后端合计 ~15 SQL + O(设备)
// Redis 串行点查），7×24 投屏即每屏 5-6 req/s
let lastTickLoad = 0
const offRealtime = subscribeRealtime((event) => {
  if (event !== 'telemetry.tick') return
  const now = Date.now()
  if (now - lastTickLoad < 5000) return
  lastTickLoad = now
  void loadData()
})

function onResize() {
  fitScale()
  ;[powerChart, socChart, loadChart, rankChart, touChart].forEach((c) => c?.resize())
}

onBeforeUnmount(() => {
  offRealtime()
  window.clearInterval(clockTimer)
  window.removeEventListener('resize', onResize)
  window.removeEventListener('keydown', onEsc)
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
  position: relative;
  flex: 1;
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
.bs-abs { overflow: hidden; display: flex; flex-direction: column; }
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
