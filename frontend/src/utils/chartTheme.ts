import type { EChartsOption } from 'echarts'

/**
 * 图表主题：从 CSS 变量取色，亮暗切换后重取即自动跟随。
 * TrendChart/ChartCard 的 option 组装统一走这里，禁止页面写死 hex。
 */

export function chartPalette(): string[] {
  const css = getComputedStyle(document.documentElement)
  const pick = (name: string) => css.getPropertyValue(name).trim() || '#888'
  return [
    pick('--chart-1'),
    pick('--chart-2'),
    pick('--chart-3'),
    pick('--chart-4'),
    pick('--chart-5'),
    pick('--chart-6')
  ]
}

export function chartAxisLabel(): string {
  return getComputedStyle(document.documentElement).getPropertyValue('--text-secondary').trim()
}

/** 次级说明文字（比轴标签更弱一级；环形图中心副标题等） */
export function chartSecondaryLabel(): string {
  return getComputedStyle(document.documentElement).getPropertyValue('--text-muted').trim()
}

export function chartSplitLine(): { lineStyle: { color: string } } {
  return {
    lineStyle: {
      color: getComputedStyle(document.documentElement).getPropertyValue('--border-base').trim()
    }
  }
}

/** 曲线图 option 骨架（统一 tooltip/legend/grid，页面只填 series 数据） */
export function lineChartBase(hours: string[], series: EChartsOption['series']): EChartsOption {
  return {
    tooltip: { trigger: 'axis' },
    legend: {
      data: (series as { name?: string }[])
        .map((s) => s.name)
        .filter((n): n is string => Boolean(n)),
      textStyle: { color: chartAxisLabel() }
    },
    grid: { left: 56, right: 24, top: 40, bottom: 28 },
    xAxis: { type: 'category', data: hours, axisLabel: { color: chartAxisLabel() } },
    yAxis: {
      type: 'value',
      axisLabel: { color: chartAxisLabel() },
      splitLine: chartSplitLine()
    },
    series
  }
}

/** 饼图 option 骨架：零值切片过滤（A4），标签走 legend 防截断 */
export function pieChartBase(data: { name: string; value: number }[], unit = ''): EChartsOption {
  const nonZero = data.filter((d) => d.value > 0)
  return {
    tooltip: { trigger: 'item', formatter: `{b}: {c}${unit} ({d}%)` },
    legend: { bottom: 0, type: 'scroll', textStyle: { color: chartAxisLabel() } },
    series: [
      {
        type: 'pie',
        radius: ['45%', '68%'],
        center: ['50%', '45%'],
        label: { show: false },
        data: nonZero
      }
    ]
  }
}

/** 柱状图 option 骨架 */
export function barChartBase(
  categories: string[],
  data: number[],
  opts: { name?: string; colorIndex?: number; unit?: string; labelInterval?: number } = {}
): EChartsOption {
  const palette = chartPalette()
  return {
    tooltip: { trigger: 'axis', formatter: `{b}: {c}${opts.unit ?? ''}` },
    grid: { left: 64, right: 24, top: 24, bottom: 28 },
    xAxis: {
      type: 'category',
      data: categories,
      // labelInterval=0 强制显示全部类目标签：站点名较长时默认自适应间隔会把相邻标签当重叠而隐藏；
      // 不传则保持 ECharts 自适应（24 小时轴等密集类目需要它）
      axisLabel: { color: chartAxisLabel(), width: 110, overflow: 'truncate', interval: opts.labelInterval }
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: chartAxisLabel() },
      splitLine: chartSplitLine()
    },
    series: [
      {
        name: opts.name,
        type: 'bar',
        data,
        barMaxWidth: 36,
        itemStyle: { color: palette[opts.colorIndex ?? 0], borderRadius: [3, 3, 0, 0] }
      }
    ]
  }
}
