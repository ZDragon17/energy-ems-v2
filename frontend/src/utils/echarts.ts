// echarts 按需注册（全项目仅用 line/pie/bar/gauge 四种图 + 基础组件）
// 全量 import * as echarts 会让整包 ~1MB 进主 chunk；按需后由 manualChunks 单独分包
import * as echarts from 'echarts/core'
import { BarChart, GaugeChart, LineChart, PieChart } from 'echarts/charts'
import {
  GridComponent,
  LegendComponent,
  TitleComponent,
  TooltipComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([
  BarChart,
  GaugeChart,
  LineChart,
  PieChart,
  GridComponent,
  LegendComponent,
  TitleComponent,
  TooltipComponent,
  CanvasRenderer
])

export default echarts

/** 图表实例类型（供调用方 `import type { ECharts }` 标注，避免为类型引全量包） */
export type { ECharts } from 'echarts/core'
