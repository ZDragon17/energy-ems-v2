<template>
  <div class="bigscreen">
    <!-- 顶部标题栏 -->
    <header class="bs-header">
      <div class="bs-title">{{ systemName }}</div>
      <div class="bs-time">{{ now }}</div>
    </header>

    <!-- 主体三栏 -->
    <main class="bs-body">
      <!-- 左列 -->
      <section class="bs-col left">
        <div class="bs-card">
          <h3>实时功率 (kW)</h3>
          <div ref="powerChartRef" class="chart"></div>
        </div>
        <div class="bs-card">
          <h3>今日收益</h3>
          <div class="big-num">¥ {{ todayRevenue }}</div>
        </div>
      </section>

      <!-- 中列 -->
      <section class="bs-col center">
        <div class="bs-card">
          <h3>储能 SOC</h3>
          <div ref="socChartRef" class="chart"></div>
        </div>
        <div class="bs-card">
          <h3>变压器负荷</h3>
          <div ref="loadChartRef" class="chart"></div>
        </div>
      </section>

      <!-- 右列 -->
      <section class="bs-col right">
        <div class="bs-card">
          <h3>实时告警</h3>
          <ul class="alert-list">
            <li v-for="a in alerts" :key="a.id" :class="'level-' + a.level">
              [{{ a.time }}] {{ a.message }}
            </li>
            <li v-if="!alerts.length" class="level-info">暂无活动告警</li>
          </ul>
        </div>
        <div class="bs-card">
          <h3>站点收益排行</h3>
          <div ref="rankChartRef" class="chart"></div>
        </div>
      </section>
    </main>

    <!-- 底部 -->
    <footer class="bs-footer">
      <div class="bs-card">
        <h3>峰平谷电量构成</h3>
        <div ref="touChartRef" class="chart"></div>
      </div>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount } from 'vue'
import echarts from '@/utils/echarts'
import { getOverview, getPowerCurve, getEnergyComposition } from '@/api/revenue'
import { getPublicWhiteLabel } from '@/api/site'
import request from '@/api/request'

const systemName = ref('工业园区能源管理中心')
const now = ref('')
const todayRevenue = ref('0.00')

interface AlertRow {
  id: number
  level: string
  time: string
  message: string
}
const alerts = ref<AlertRow[]>([])

const powerChartRef = ref<HTMLElement>()
const socChartRef = ref<HTMLElement>()
const loadChartRef = ref<HTMLElement>()
const rankChartRef = ref<HTMLElement>()
const touChartRef = ref<HTMLElement>()

let charts: echarts.ECharts[] = []
let timer: number

const tick = () => {
  const d = new Date()
  now.value = d.toLocaleString('zh-CN', { hour12: false })
}

/** 空的 24h 折线底图，数据到达后 setOption 填充（x 轴用后端滚动窗口小时标签） */
const powerOption = (hours: string[], data: number[]) => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'axis' },
  grid: { left: 40, right: 20, top: 20, bottom: 30 },
  xAxis: { type: 'category', data: hours },
  yAxis: { type: 'value' },
  series: [{ data, type: 'line', smooth: true, areaStyle: {} }]
})

const gaugeOption = (value: number, max: number, unit: string) => ({
  backgroundColor: 'transparent',
  series: [{
    type: 'gauge', startAngle: 200, endAngle: -20, min: 0, max,
    progress: { show: true }, detail: { formatter: `{value}${unit}` },
    data: [{ value }]
  }]
})

const rankOption = (names: string[], values: number[]) => ({
  backgroundColor: 'transparent',
  grid: { left: 80, right: 20, top: 10, bottom: 20 },
  xAxis: { type: 'value' },
  yAxis: { type: 'category', data: names },
  series: [{ type: 'bar', data: values }]
})

const touOption = (data: { value: number; name: string }[]) => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'item' },
  series: [{
    type: 'pie', radius: ['40%', '70%'],
    data
  }]
})

/** 拉取活动告警（取最近 10 条，兼容 records/list 两种分页形状） */
async function loadAlerts() {
  try {
    const r = await request.get<unknown, { records?: Record<string, unknown>[]; list?: Record<string, unknown>[] }>(
      '/alert/records', { params: { status: 'active', page: 1, size: 10 } })
    const rows = r?.records || r?.list || []
    alerts.value = rows.map((a, i) => ({
      id: Number(a.id ?? i),
      level: String(a.level ?? 'info'),
      time: String(a.occurTime ?? '').slice(5, 16).replace('T', ' '),
      message: String(a.message ?? '')
    }))
  } catch {
    /* 告警拉取失败保持空态 */
  }
}

/** 拉取大屏全部真实数据并刷新图表 */
async function loadData() {
  try {
    const [overview, curve, composition, ranking] = await Promise.allSettled([
      getOverview(),
      getPowerCurve(),
      getEnergyComposition(),
      request.get<unknown, { name: string; value: number }[]>('/dashboard/site-revenue-ranking', { params: { days: 7 } })
    ])
    if (overview.status === 'fulfilled' && overview.value) {
      todayRevenue.value = Number(overview.value.todayRevenue ?? 0).toLocaleString('zh-CN', {
        minimumFractionDigits: 2, maximumFractionDigits: 2
      })
      charts[1]?.setOption(gaugeOption(Number(overview.value.soc ?? 0), 100, '%'))
      charts[2]?.setOption(gaugeOption(Number(overview.value.transformerLoadPct ?? 0), 100, '%'))
    }
    if (curve.status === 'fulfilled' && curve.value?.load?.length) {
      const hours = curve.value.hours?.length
        ? curve.value.hours
        : Array.from({ length: 24 }, (_, i) => i + ':00')
      charts[0]?.setOption(powerOption(hours, curve.value.load))
    }
    if (composition.status === 'fulfilled' && composition.value?.length) {
      charts[4]?.setOption(touOption(composition.value.map((i) => ({ name: i.name, value: i.value }))))
    }
    if (ranking.status === 'fulfilled' && Array.isArray(ranking.value)) {
      charts[3]?.setOption(rankOption(
        ranking.value.map((i) => i.name),
        ranking.value.map((i) => i.value)
      ))
    }
  } catch {
    /* 任一数据源失败时对应图表保持空态 */
  }
  await loadAlerts()
}

onMounted(() => {
  tick()
  timer = window.setInterval(tick, 1000)

  const mk = (el: HTMLElement | undefined, option: any) => {
    if (!el) return
    const c = echarts.init(el, 'dark')
    c.setOption(option)
    charts.push(c)
  }

  // 顺序与 charts 下标对应：0 功率曲线 1 SOC 2 变压器负荷 3 收益排行 4 峰平谷
  mk(powerChartRef.value, powerOption(Array.from({ length: 24 }, (_, i) => i + ':00'), new Array(24).fill(0)))
  mk(socChartRef.value, gaugeOption(0, 100, '%'))
  mk(loadChartRef.value, gaugeOption(0, 100, '%'))
  mk(rankChartRef.value, rankOption([], []))
  mk(touChartRef.value, touOption([]))

  // 白标系统名（公开接口，失败用默认值）
  getPublicWhiteLabel()
    .then((w) => { if (w?.systemName) systemName.value = w.systemName })
    .catch(() => { /* 用默认标题 */ })

  loadData()
  window.addEventListener('resize', resize)
})

const resize = () => charts.forEach((c) => c.resize())

onBeforeUnmount(() => {
  window.clearInterval(timer)
  window.removeEventListener('resize', resize)
  charts.forEach((c) => c.dispose())
})
</script>

<style scoped>
.bigscreen {
  width: 100vw;
  height: 100vh;
  background: radial-gradient(ellipse at center, #0d2240 0%, #050d1a 100%);
  color: #cfe6ff;
  display: flex;
  flex-direction: column;
  padding: 16px;
  box-sizing: border-box;
}
.bs-header {
  display: flex; justify-content: space-between; align-items: center;
  height: 60px; border-bottom: 1px solid #1e3a5f;
}
.bs-title { font-size: 28px; font-weight: 600; color: #4fc3f7; letter-spacing: 4px; }
.bs-time { font-size: 16px; color: #90caf9; }
.bs-body { flex: 1; display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 16px; padding: 16px 0; }
.bs-col { display: flex; flex-direction: column; gap: 16px; }
.bs-card {
  background: rgba(30, 58, 95, 0.35); border: 1px solid #1e3a5f; border-radius: 6px;
  padding: 12px; flex: 1; display: flex; flex-direction: column;
}
.bs-card h3 { margin: 0 0 8px; font-size: 14px; color: #90caf9; font-weight: 500; }
.chart { flex: 1; min-height: 180px; }
.big-num { font-size: 48px; color: #ffd54f; text-align: center; margin-top: 30px; }
.alert-list { list-style: none; padding: 0; margin: 0; overflow-y: auto; }
.alert-list li { padding: 6px 4px; border-bottom: 1px dashed #1e3a5f; font-size: 13px; }
.level-urgent { color: #ef5350; }
.level-important { color: #ffa726; }
.level-info { color: #4fc3f7; }
.bs-footer { height: 200px; }
</style>
