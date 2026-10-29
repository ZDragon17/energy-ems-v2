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
import * as echarts from 'echarts'

const systemName = ref('工业园区能源管理中心')
const now = ref('')
const todayRevenue = ref('12,580.00')
const alerts = ref([
  { id: 1, level: 'urgent', time: '14:23', message: 'PCS #1 高温告警' },
  { id: 2, level: 'important', time: '13:58', message: '电表 M03 通信中断' },
  { id: 3, level: 'info', time: '12:10', message: '充电桩 C05 充满自停' }
])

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

onMounted(() => {
  tick()
  timer = window.setInterval(tick, 1000)

  const mk = (el: HTMLElement | undefined, option: any) => {
    if (!el) return
    const c = echarts.init(el, 'dark')
    c.setOption(option)
    charts.push(c)
  }

  mk(powerChartRef.value, {
    backgroundColor: 'transparent',
    grid: { left: 40, right: 20, top: 20, bottom: 30 },
    xAxis: { type: 'category', data: Array.from({ length: 24 }, (_, i) => i + ':00') },
    yAxis: { type: 'value' },
    series: [{ data: [120,90,80,70,75,100,260,520,780,920,1050,1100,980,1020,1150,1080,960,720,480,320,220,180,150,130], type: 'line', smooth: true, areaStyle: {} }]
  })

  mk(socChartRef.value, {
    backgroundColor: 'transparent',
    series: [{
      type: 'gauge', startAngle: 200, endAngle: -20, min: 0, max: 100,
      progress: { show: true }, detail: { formatter: '{value}%' },
      data: [{ value: 62 }]
    }]
  })

  mk(loadChartRef.value, {
    backgroundColor: 'transparent',
    series: [{
      type: 'gauge', min: 0, max: 1000,
      detail: { formatter: '{value} kW' },
      data: [{ value: 680 }]
    }]
  })

  mk(rankChartRef.value, {
    backgroundColor: 'transparent',
    grid: { left: 80, right: 20, top: 10, bottom: 20 },
    xAxis: { type: 'value' },
    yAxis: { type: 'category', data: ['A厂', 'B厂', 'C厂', 'D车间'] },
    series: [{ type: 'bar', data: [8200, 6500, 4200, 2800] }]
  })

  mk(touChartRef.value, {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'item' },
    series: [{
      type: 'pie', radius: ['40%', '70%'],
      data: [
        { value: 3200, name: '峰段' },
        { value: 5800, name: '平段' },
        { value: 2100, name: '谷段' }
      ]
    }]
  })

  window.addEventListener('resize', resize)
})

const resize = () => charts.forEach(c => c.resize())

onBeforeUnmount(() => {
  window.clearInterval(timer)
  window.removeEventListener('resize', resize)
  charts.forEach(c => c.dispose())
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
