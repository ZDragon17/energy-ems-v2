<template>
  <svg
    :width="fitContent ? '100%' : width"
    :height="fitContent ? '100%' : height"
    :viewBox="viewBox"
    preserveAspectRatio="xMidYMid meet"
    class="ol-render"
    @pointerdown="$emit('canvasClick')"
  >
    <defs>
      <marker id="ol-arrow" markerWidth="10" markerHeight="8" refX="8" refY="4" orient="auto">
        <path d="M0,0 L8,4 L0,8 z" fill="#5a7ea6" />
      </marker>
    </defs>

    <!-- 连线：端点取两图元中心连线与图元边界近似交点（中点即可，v1 图元几何已知）。
         pointer-events:none —— 连线无交互，且几何穿过图元时不得抢走图元的点选/拖拽
         （R55 实测：disconnector 方框中心空心，点击穿透到连线导致图元选不中） -->
    <line
      v-for="(link, i) in svg.links"
      :key="'l' + i"
      :x1="centerOf(link.from).x"
      :y1="centerOf(link.from).y"
      :x2="centerOf(link.to).x"
      :y2="centerOf(link.to).y"
      stroke="#5a7ea6"
      stroke-width="3"
      marker-end="url(#ol-arrow)"
      style="pointer-events: none"
    />

    <!-- 图元 -->
    <g
      v-for="node in svg.nodes"
      :key="node.id"
      :transform="`translate(${node.x}, ${node.y})`"
      class="ol-node"
      :class="{ selected: node.id === selectedId }"
      @pointerdown.stop="$emit('nodeClick', node, $event)"
    >
      <!-- 透明命中区：图元多为空心几何（方框/圆环），中心空白处点击会穿透到画布。
           透明矩形铺满图元包围盒，保证整块区域可点选（R55 实测） -->
      <rect x="0" y="0" :width="NODE_W" height="46" fill="transparent" />
      <!-- 母线：粗横线 -->
      <rect v-if="node.type === 'busbar'" x="0" y="0" :width="NODE_W" height="10" rx="2" fill="#4fc3f7" />
      <!-- 断路器/刀闸：方框（遥信分合变色） -->
      <rect
        v-else-if="node.type === 'breaker' || node.type === 'disconnector'"
        :x="NODE_W / 2 - 16"
        y="0"
        width="32"
        height="32"
        rx="3"
        :fill="nodeStatus(node) === 'closed' ? '#2e7d32' : nodeStatus(node) === 'open' ? '#b71c1c' : '#37474f'"
        stroke="#9fc5f8"
        stroke-width="2"
      />
      <!-- 变压器：双圆 -->
      <g v-else-if="node.type === 'transformer'">
        <circle :cx="NODE_W / 2" cy="10" r="14" fill="none" stroke="#ffd54f" stroke-width="3" />
        <circle :cx="NODE_W / 2" cy="34" r="14" fill="none" stroke="#ffd54f" stroke-width="3" />
      </g>
      <!-- 光伏：三角+线 -->
      <g v-else-if="node.type === 'pv'">
        <path :d="`M${NODE_W / 2 - 18},6 L${NODE_W / 2 + 18},6 L${NODE_W / 2},30 z`" fill="#ffd54f" opacity="0.85" />
        <line :x1="NODE_W / 2" y1="30" :x2="NODE_W / 2" y2="44" stroke="#5a7ea6" stroke-width="3" />
      </g>
      <!-- 储能：电池矩形 -->
      <g v-else-if="node.type === 'storage'">
        <rect :x="NODE_W / 2 - 20" y="4" width="40" height="26" rx="4" fill="#4ade80" opacity="0.8" />
        <rect :x="NODE_W / 2 + 20" y="10" width="6" height="14" rx="2" fill="#4ade80" />
        <text :x="NODE_W / 2" y="23" text-anchor="middle" font-size="14" fill="#0b1626">{{ socLabel(node) }}</text>
      </g>
      <!-- 电表：圆圈 V/A -->
      <g v-else-if="node.type === 'meter'">
        <circle :cx="NODE_W / 2" cy="18" r="16" fill="#0b1626" stroke="#4fc3f7" stroke-width="2" />
        <text :x="NODE_W / 2" y="24" text-anchor="middle" font-size="16" fill="#4fc3f7">kWh</text>
      </g>
      <!-- 负荷：箭头方块 -->
      <g v-else>
        <rect :x="NODE_W / 2 - 18" y="2" width="36" height="30" rx="3" fill="#ef9a9a" opacity="0.75" />
        <path :d="`M${NODE_W / 2 - 8},17 L${NODE_W / 2 + 4},17 M${NODE_W / 2 - 2},11 L${NODE_W / 2 + 6},17 L${NODE_W / 2 - 2},23`"
              stroke="#0b1626" stroke-width="3" fill="none" />
      </g>

      <!-- 名称 -->
      <text :x="NODE_W / 2" y="66" text-anchor="middle" font-size="20" fill="#e3f2fd">{{ node.label }}</text>
      <!-- 遥测数值绑定 -->
      <text v-for="(b, bi) in valueBindings(node)" :key="bi"
            :x="NODE_W / 2" :y="88 + bi * 24" text-anchor="middle" font-size="18" fill="#ffd54f">
        {{ b.metric }} = {{ valueOf(node, b.metric) ?? '--' }}
      </text>
    </g>
  </svg>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { OlNode, OlSvg } from '@/api/oneLine'
import { OL_CANVAS_H, OL_CANVAS_W } from '@/api/oneLine'

/**
 * 一次图渲染器（编辑器/运行态共用）：svg 图元 + 拓扑连线 + 点位绑定值显示。
 * 实时值由父组件注入 values（metric → 值）与 statusOf（遥信分合），本组件纯渲染。
 */
const props = defineProps<{
  svg: OlSvg
  width: number
  height: number
  selectedId?: string
  /** metric → 实时值（运行态注入；编辑器不传显示占位） */
  values?: Record<string, number | string | null>
  /** 绑定 status 的节点 id → 'open' | 'closed'（遥信） */
  statusByNode?: Record<string, string>
  /** 运行态：按图元包围盒自适应铺满容器（编辑器用整画布坐标） */
  fitContent?: boolean
}>()

defineEmits<{ nodeClick: [node: OlNode, e: PointerEvent]; canvasClick: [] }>()

const NODE_W = 160

/** 包围盒 viewBox：fitContent 时裁到内容 + 边距，避免大画布上图形挤在一角 */
const viewBox = computed(() => {
  if (!props.fitContent || !props.svg.nodes.length) {
    return `0 0 ${OL_CANVAS_W} ${OL_CANVAS_H}`
  }
  const pad = 140
  const xs = props.svg.nodes.map((n) => n.x)
  const ys = props.svg.nodes.map((n) => n.y)
  const minX = Math.min(...xs) - pad
  const minY = Math.min(...ys) - pad
  const maxX = Math.max(...xs) + NODE_W + pad
  const maxY = Math.max(...ys) + 140 + pad
  return `${minX} ${minY} ${maxX - minX} ${maxY - minY}`
})

function centerOf(nodeId: string): { x: number; y: number } {
  const n = props.svg.nodes.find((x) => x.id === nodeId)
  if (!n) return { x: 0, y: 0 }
  const h = n.type === 'busbar' ? 10 : n.type === 'transformer' ? 48 : 44
  return { x: n.x + NODE_W / 2, y: n.y + h / 2 }
}

function valueBindings(node: OlNode) {
  return node.bindings.filter((b) => b.role === 'value')
}

function valueOf(node: OlNode, metric: string): number | string | null {
  return props.values?.[node.id + ':' + metric] ?? null
}

/** 遥信状态：statusByNode 优先，缺省按数值绑定猜测（>0 视为合） */
function nodeStatus(node: OlNode): string {
  const explicit = props.statusByNode?.[node.id]
  if (explicit) return explicit
  const b = node.bindings.find((x) => x.role === 'status')
  if (!b) return 'unknown'
  const v = props.values?.[node.id + ':' + b.metric]
  if (v == null) return 'unknown'
  return Number(v) > 0 ? 'closed' : 'open'
}

function socLabel(node: OlNode): string {
  const b = node.bindings.find((x) => x.role === 'value' && x.metric.toLowerCase().includes('soc'))
  if (!b) return ''
  const v = props.values?.[node.id + ':' + b.metric]
  return v == null ? '--' : `${Math.round(Number(v))}%`
}

defineExpose({ OL_CANVAS_W, OL_CANVAS_H })
</script>

<style scoped>
.ol-render {
  display: block;
}
.ol-node {
  cursor: pointer;
}
.ol-node.selected .ol-node,
.ol-node.selected {
  filter: drop-shadow(0 0 6px rgba(255, 213, 79, 0.9));
}
</style>
