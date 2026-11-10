<template>
  <div class="rule-flow">
    <!-- 工具栏 -->
    <div class="rf-toolbar">
      <span class="rf-title">规则流图</span>
      <span class="rf-sub">
        自上而下匹配、命中即停 · 站点规则优先，「全部站点」兜底{{ canWrite ? ' · 拖拽调序，拖到其他泳道改站点' : '' }} · 点击节点编辑
      </span>
      <span class="rf-flex" />
      <el-checkbox v-model="onlyEnabled" size="small">仅看启用</el-checkbox>
      <div class="rf-zoom">
        <el-button size="small" text aria-label="缩小" :disabled="zoom <= MIN_ZOOM" @click="zoomBy(-0.1)">
          <el-icon><Minus /></el-icon>
        </el-button>
        <span class="rf-zoom-val" aria-live="polite">{{ Math.round(zoom * 100) }}%</span>
        <el-button size="small" text aria-label="放大" :disabled="zoom >= MAX_ZOOM" @click="zoomBy(0.1)">
          <el-icon><Plus /></el-icon>
        </el-button>
        <el-button size="small" text :disabled="zoom === 1" @click="zoom = 1">重置</el-button>
      </div>
    </div>

    <!-- 画板：点阵网格 + 遥测总线 + 站点泳道 -->
    <div ref="canvasRef" class="rf-canvas" :class="{ 'is-empty': !rows.length }">
      <el-empty
        v-if="!rows.length"
        :image-size="64"
        :description="rules.length ? '没有启用中的规则' : '暂无规则，点击右上角「新建规则」'"
      />
      <div v-else class="rf-viewport">
        <svg
          ref="svgRef"
          class="rf-svg"
          :class="{ 'is-dragging': dragging }"
          :width="CANVAS_W * zoom"
          :height="canvasH * zoom"
          :viewBox="`0 0 ${CANVAS_W} ${canvasH}`"
        >
          <!-- 站点泳道（拖拽中在末尾补出无规则站点的空泳道，作为改绑落点） -->
          <g
            v-for="lane in lanes"
            :key="lane.key"
            class="rf-lane"
            :class="{ 'is-target': drop?.lane.key === lane.key, 'is-ghost': lane.ghost }"
          >
            <rect class="rf-zone" :x="LANE_X" :y="lane.y" :width="LANE_W" :height="lane.h" rx="12" />
            <text class="rf-zone-label" :x="COND.x" :y="lane.y + 25">
              {{ lane.label }}<tspan class="rf-zone-meta" dx="8">{{ laneMeta(lane) }}</tspan>
            </text>
          </g>

          <!-- 遥测源 → 主干总线 -->
          <path v-if="slots.length" class="rf-wire rf-trunk" :d="trunkPath" />
          <g class="rf-node rf-src">
            <rect :x="SRC.x" :y="SRC.y" :width="SRC.w" :height="SRC.h" rx="10" />
            <circle class="rf-src-dot" :cx="SRC.x + 22" :cy="SRC.y + SRC.h / 2" r="4" />
            <text class="rf-src-label" :x="SRC.x + 36" :y="SRC.y + SRC.h / 2 + 5">遥测上报</text>
            <circle class="rf-conn" :cx="TRUNK_X" :cy="SRC.y + SRC.h" r="3.5" />
          </g>

          <!-- 插入位置指示线 -->
          <line
            v-if="drop && !drop.noop && drop.insertY != null"
            class="rf-insert"
            :x1="LANE_X + 14"
            :x2="LANE_X + LANE_W - 14"
            :y1="drop.insertY"
            :y2="drop.insertY"
          />

          <!-- 规则行：主干分支 → 条件 → 动作（被拖行最后绘制，压在其他行之上） -->
          <g
            v-for="slot in renderSlots"
            :key="slot.rule.id"
            class="rf-row"
            :class="[levelClass(slot.rule.level), {
              disabled: slot.rule.enabled !== 1,
              dragging: dragging && drag?.id === slot.rule.id
            }]"
          >
            <circle class="rf-junction" :cx="TRUNK_X" :cy="portY(slot)" r="3" />
            <path class="rf-wire" :d="`M ${TRUNK_X} ${portY(slot)} H ${COND.x - ARROW_L + 1}`" />
            <polygon class="rf-head" :points="arrowPts(COND.x, portY(slot))" />
            <path class="rf-wire" :d="`M ${COND.x + COND.w} ${portY(slot)} H ${ACT.x - ARROW_L + 1}`" />
            <polygon class="rf-head" :points="arrowPts(ACT.x, portY(slot))" />

            <!-- 条件节点（可拖拽 / 点击编辑） -->
            <g
              class="rf-node rf-cond"
              :class="{ 'no-write': !canWrite }"
              :transform="`translate(0, ${topOf(slot)})`"
              tabindex="0"
              role="button"
              :aria-label="`${slot.lane.label}：${slot.rule.metric} ${opLabel(slot.rule.op)} ${slot.rule.threshold}`"
              @pointerdown="onDragStart($event, slot)"
              @click="onNodeClick(slot.rule)"
              @keydown.enter.prevent="emit('edit', slot.rule)"
              @keydown.alt.up.prevent="nudge(slot, -1)"
              @keydown.alt.down.prevent="nudge(slot, 1)"
            >
              <title>{{ canWrite ? '点击编辑 · 按住拖拽调整顺序或站点 · 选中后 Alt+↑/↓ 调整顺序' : '点击查看' }}</title>
              <rect :x="COND.x" y="0" :width="COND.w" :height="NODE_H" rx="10" />
              <rect class="rf-cond-tab" :x="COND.x" y="0" width="6" :height="NODE_H" rx="3" />
              <text class="rf-node-kind" :x="COND.x + 18" y="22">条件</text>
              <text class="rf-expr" :x="COND.x + 18" y="48">
                {{ slot.rule.metric }} {{ opLabel(slot.rule.op) }} {{ slot.rule.threshold }}
              </text>
              <text class="rf-sub-line" :x="COND.x + 18" y="68">
                {{ slot.rule.deviceId ? `设备 #${slot.rule.deviceId}` : '全部设备' }}
              </text>
              <circle class="rf-conn" :cx="COND.x + COND.w" :cy="NODE_H / 2" r="3.5" />
            </g>

            <!-- 动作节点（跟随拖拽；点击同样进编辑） -->
            <g
              class="rf-node rf-act"
              :transform="`translate(0, ${topOf(slot)})`"
              @click="onNodeClick(slot.rule)"
            >
              <title>{{ slot.rule.messageTpl?.trim() || '默认文案' }}</title>
              <rect :x="ACT.x" y="0" :width="ACT.w" :height="NODE_H" rx="10" />
              <text class="rf-node-kind" :x="ACT.x + 18" y="22">动作</text>
              <text class="rf-act-level" :x="ACT.x + 54" y="22">{{ levelLabel(slot.rule.level) }}告警</text>
              <text class="rf-tpl" :x="ACT.x + 18" y="48">{{ shortTpl(slot.rule) }}</text>
              <text class="rf-sub-line" :x="ACT.x + 18" y="68">{{ stateLabel(slot.rule) }}</text>
            </g>
          </g>
        </svg>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { AlertRule } from '@/api/alertRule'
import { GLOBAL_KEY, buildOrder, siteKey as keyOf, siteOrderOf } from './ruleOrder'

/**
 * 告警规则画板（可写）：
 * - 布局即匹配语义：自上而下、命中即停；站点泳道优先，「全部站点」泳道兜底
 *   （与后端 ThresholdNode.MATCH_ORDER 一致：站点优先 → sort 升序 → id 倒序）；
 * - 条件节点指针拖拽：泳道内上下 = 调顺序，拖到其他泳道 = 改站点绑定（拖拽中补出无规则站点的空泳道）；
 * - 拖拽结束 emit commit（全量有序 ids，含「仅看启用」隐藏的规则），持久化由父组件调 API；
 * - 点击节点走右侧编辑抽屉（拖拽过后的 click 被抑制）。
 */
const props = defineProps<{
  rules: AlertRule[]
  siteNames?: Record<number, string>
  silencedIds?: Set<number>
  /** 是否可写（管理员）：false 时节点不可拖拽，仅点击编辑 */
  canWrite?: boolean
}>()

const emit = defineEmits<{
  edit: [rule: AlertRule]
  /** 拖拽落点持久化：orderedIds=全量目标顺序；movedId/newSiteId=被拖规则及其目标站点（null=全部站点） */
  commit: [payload: { orderedIds: number[]; movedId: number; newSiteId: number | null }]
}>()

const onlyEnabled = ref(false)
const rows = computed(() =>
  onlyEnabled.value ? props.rules.filter((r) => r.enabled === 1) : props.rules
)

// ---- 画布布局常量（设计坐标；缩放只改 svg 尺寸，viewBox 不变）----
const SRC = { x: 24, y: 20, w: 136, h: 44 }
/** 主干总线 x：源节点底部中点垂直向下 */
const TRUNK_X = SRC.x + SRC.w / 2
const LANE_X = 132
const COND = { x: 196, w: 300 }
const ACT = { x: 580, w: 360 }
const NODE_H = 84
const LANE_W = ACT.x + ACT.w + 20 - LANE_X
const CANVAS_W = LANE_X + LANE_W + 20
const ZONES_Y = SRC.y + SRC.h + 24
const ZONE_HEAD = 40
const ZONE_PAD = 16
const ROW_GAP = 18
const ROW_H = NODE_H + ROW_GAP
/** 空泳道（仅拖拽中出现）的主体高度：容得下被拖节点，不遮住泳道标题与提示 */
const EMPTY_H = 96
const LANE_GAP = 16
const ARROW_L = 9
/** 拖拽中额外补出的空站点泳道上限（站点很多时其余改绑走编辑抽屉） */
const MAX_GHOST = 8

// ---- 缩放 ----
const MIN_ZOOM = 0.5
const MAX_ZOOM = 2
const zoom = ref(1)
function zoomBy(d: number) {
  zoom.value = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, Math.round((zoom.value + d) * 10) / 10))
}

// ---- 拖拽状态 ----
interface DragState {
  id: number
  rule: AlertRule
  /** 按下时节点顶边（设计坐标）：拖拽中泳道变化也不影响跟手 */
  startTop: number
  /** 按下时指针设计坐标 Y */
  startY: number
  /** 指针位移（设计坐标） */
  dy: number
  /** 超过 4px 才算拖拽（否则视为点击） */
  moved: boolean
  /** 最近一次指针 clientY（自动滚动时据此重算位移） */
  clientY: number
}
const drag = ref<DragState | null>(null)
const dragging = computed(() => !!drag.value?.moved)
const svgRef = ref<SVGSVGElement>()
const canvasRef = ref<HTMLDivElement>()

// ---- 泳道：站点按全量规则首次出现序（后端已按 sort 升序），「全部站点」恒在最后 ----
const siteOrder = computed(() => siteOrderOf(props.rules))

interface Lane {
  key: string
  siteId: number | null
  label: string
  rules: AlertRule[]
  /** 拖拽中补出的空泳道 */
  ghost: boolean
  y: number
  h: number
}

const lanes = computed<Lane[]>(() => {
  const visible = new Map<string, AlertRule[]>()
  for (const r of rows.value) {
    const k = keyOf(r.siteId)
    if (!visible.has(k)) visible.set(k, [])
    visible.get(k)!.push(r)
  }
  const specs: Array<Pick<Lane, 'siteId' | 'rules' | 'ghost'>> = []
  for (const sid of siteOrder.value) {
    const rules = visible.get(keyOf(sid))
    if (rules?.length) specs.push({ siteId: sid, rules, ghost: false })
  }
  const globalRules = visible.get(GLOBAL_KEY) ?? []
  if (globalRules.length) specs.push({ siteId: null, rules: globalRules, ghost: false })
  // 拖拽中：只在末尾追加空泳道，已有泳道不位移（被拖节点与指针不脱手）
  if (dragging.value) {
    const shown = new Set(specs.map((s) => keyOf(s.siteId)))
    const candidates = [
      ...siteOrder.value,
      ...Object.keys(props.siteNames ?? {}).map(Number).sort((a, b) => a - b)
    ]
    let added = 0
    for (const sid of candidates) {
      if (added >= MAX_GHOST) break
      if (shown.has(keyOf(sid))) continue
      shown.add(keyOf(sid))
      specs.push({ siteId: sid, rules: [], ghost: true })
      added++
    }
    if (!shown.has(GLOBAL_KEY)) specs.push({ siteId: null, rules: [], ghost: true })
  }
  let y = ZONES_Y
  return specs.map((s) => {
    const body = s.rules.length ? s.rules.length * ROW_H - ROW_GAP : EMPTY_H
    const lane: Lane = {
      ...s,
      key: keyOf(s.siteId),
      label: s.siteId == null ? '全部站点' : siteName(s.siteId),
      y,
      h: ZONE_HEAD + body + ZONE_PAD
    }
    y += lane.h + LANE_GAP
    return lane
  })
})

const canvasH = computed(() => {
  const last = lanes.value[lanes.value.length - 1]
  return last ? last.y + last.h + 24 : ZONES_Y + 24
})

// ---- 槽位：节点静态顶边由泳道推出（唯一坐标源，连线/箭头/落点全部由此派生）----
interface Slot {
  rule: AlertRule
  lane: Lane
  /** 泳道内序号 */
  intra: number
  /** 节点静态顶边（设计坐标） */
  top: number
}
const slots = computed<Slot[]>(() =>
  lanes.value.flatMap((lane) =>
    lane.rules.map((rule, intra) => ({ rule, lane, intra, top: lane.y + ZONE_HEAD + intra * ROW_H }))
  )
)
/** SVG 无 z-index：被拖行最后绘制，压在其他行之上 */
const renderSlots = computed(() => {
  const d = drag.value
  if (!d?.moved) return slots.value
  return [
    ...slots.value.filter((s) => s.rule.id !== d.id),
    ...slots.value.filter((s) => s.rule.id === d.id)
  ]
})

/** 被拖节点实时顶边（夹在画布范围内） */
function dragTop(d: DragState): number {
  return Math.min(canvasH.value - NODE_H, Math.max(ZONES_Y, d.startTop + d.dy))
}
function topOf(slot: Slot): number {
  const d = drag.value
  return d?.id === slot.rule.id ? dragTop(d) : slot.top
}
const portY = (slot: Slot) => topOf(slot) + NODE_H / 2

const trunkPath = computed(() => {
  const ys = slots.value.map(portY)
  return `M ${TRUNK_X} ${SRC.y + SRC.h} V ${ys.length ? Math.max(...ys) : SRC.y + SRC.h}`
})

/** 箭头三角：箭尖贴节点左缘、朝右 */
function arrowPts(x: number, y: number): string {
  const tip = x - 0.5
  return `${tip},${y} ${tip - ARROW_L},${y - 4.5} ${tip - ARROW_L},${y + 4.5}`
}

// ---- 落点：按被拖节点中心命中泳道，再按泳道内其余节点中心定插入位 ----
interface DropInfo {
  lane: Lane
  /** 在目标泳道「其余可见规则」中的插入序号 */
  idx: number
  others: Slot[]
  /** 原地放回：不提交 */
  noop: boolean
  /** 插入指示线 y（空泳道为 null，整条泳道高亮即可） */
  insertY: number | null
}
const drop = computed<DropInfo | null>(() => {
  const d = drag.value
  if (!d?.moved) return null
  const src = slots.value.find((s) => s.rule.id === d.id)
  if (!src || !lanes.value.length) return null
  const centerY = dragTop(d) + NODE_H / 2
  let lane = lanes.value[0]
  let best = Infinity
  for (const l of lanes.value) {
    const dist = centerY < l.y ? l.y - centerY : centerY > l.y + l.h ? centerY - l.y - l.h : 0
    if (dist < best) {
      best = dist
      lane = l
    }
  }
  const others = slots.value.filter((s) => s.lane.key === lane.key && s.rule.id !== d.id)
  const idx = others.filter((s) => s.top + NODE_H / 2 < centerY).length
  const noop = lane.key === src.lane.key && idx === src.intra
  let insertY: number | null = null
  if (others.length) {
    insertY = idx < others.length
      ? others[idx].top - ROW_GAP / 2
      : others[others.length - 1].top + NODE_H + ROW_GAP / 2
  }
  return { lane, idx, others, noop, insertY }
})

// ---- 指针拖拽 ----
/** 指针 clientY → 设计坐标 Y（svg 按 zoom 缩放；滚动已体现在 getBoundingClientRect） */
function toDesignY(clientY: number): number | null {
  const rect = svgRef.value?.getBoundingClientRect()
  return rect ? (clientY - rect.top) / zoom.value : null
}

function onDragStart(e: PointerEvent, slot: Slot) {
  if (!props.canWrite || e.button !== 0 || drag.value) return
  const y0 = toDesignY(e.clientY)
  if (y0 == null) return
  e.preventDefault() // 防文本选中；click 仍会派发
  drag.value = {
    id: slot.rule.id,
    rule: slot.rule,
    startTop: slot.top,
    startY: y0,
    dy: 0,
    moved: false,
    clientY: e.clientY
  }
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
  window.addEventListener('pointercancel', onPointerCancel)
  window.addEventListener('keydown', onKeyDown)
}

function updateDy() {
  const d = drag.value
  if (!d) return
  const y = toDesignY(d.clientY)
  if (y == null) return
  d.dy = y - d.startY
  if (!d.moved && Math.abs(d.dy) > 4) {
    d.moved = true
    startAutoScroll()
  }
}
function onPointerMove(ev: PointerEvent) {
  if (!drag.value) return
  drag.value.clientY = ev.clientY
  updateDy()
}
function onPointerUp(ev: PointerEvent) {
  // 只认主键松开（触屏/笔亦为 0）；拖拽中误触其他键不提交
  if (ev.button !== 0) return
  endDrag(true)
}
function onPointerCancel() {
  endDrag(false)
}
function onKeyDown(ev: KeyboardEvent) {
  if (ev.key === 'Escape') endDrag(false)
}

/** 拖到画板上下边缘时自动滚动（画板限高，跨远处泳道必须滚动） */
let rafId = 0
function startAutoScroll() {
  if (rafId) return
  const EDGE = 48
  const step = () => {
    const d = drag.value
    const el = canvasRef.value
    if (!d?.moved || !el) {
      rafId = 0
      return
    }
    const r = el.getBoundingClientRect()
    let v = 0
    if (d.clientY < r.top + EDGE) v = -Math.min(18, Math.ceil((r.top + EDGE - d.clientY) / 3))
    else if (d.clientY > r.bottom - EDGE) v = Math.min(18, Math.ceil((d.clientY - r.bottom + EDGE) / 3))
    if (v) {
      const before = el.scrollTop
      el.scrollTop += v
      if (el.scrollTop !== before) updateDy()
    }
    rafId = requestAnimationFrame(step)
  }
  rafId = requestAnimationFrame(step)
}
function stopAutoScroll() {
  if (rafId) cancelAnimationFrame(rafId)
  rafId = 0
}

function detach() {
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  window.removeEventListener('pointercancel', onPointerCancel)
  window.removeEventListener('keydown', onKeyDown)
  stopAutoScroll()
}
onBeforeUnmount(() => {
  detach()
  drag.value = null
})
// 拖拽中规则被刷新（泳道/槽位重排）：落点会错位，直接取消本次拖拽
watch(
  () => props.rules,
  () => {
    if (drag.value) endDrag(false)
  }
)

let lastDragEndAt = 0
function endDrag(commit: boolean) {
  detach()
  const d = drag.value
  // 先取落点（依赖 drag 的 computed），再清状态
  const info = drop.value
  drag.value = null
  if (!d?.moved) return
  lastDragEndAt = Date.now()
  if (!commit || !info || info.noop) return
  const anchorId = info.others[info.idx]?.rule.id ?? null
  const afterId = anchorId == null && info.others.length ? info.others[info.others.length - 1].rule.id : null
  emit('commit', {
    orderedIds: buildOrder(props.rules, d.id, info.lane.siteId, anchorId, afterId),
    movedId: d.id,
    newSiteId: info.lane.siteId
  })
}

/** 键盘调序（拖拽的无障碍等价操作）：Alt+↑/↓ 在本泳道内上移/下移一位 */
function nudge(slot: Slot, dir: -1 | 1) {
  if (!props.canWrite || drag.value) return
  const others = slots.value.filter((s) => s.lane.key === slot.lane.key && s.rule.id !== slot.rule.id)
  const idx = slot.intra + dir
  if (idx < 0 || idx > others.length) return
  const anchorId = others[idx]?.rule.id ?? null
  const afterId = anchorId == null && others.length ? others[others.length - 1].rule.id : null
  emit('commit', {
    orderedIds: buildOrder(props.rules, slot.rule.id, slot.lane.siteId, anchorId, afterId),
    movedId: slot.rule.id,
    newSiteId: slot.lane.siteId
  })
}

/** 拖拽后的 click 抑制：拖过就不再触发编辑 */
function onNodeClick(rule: AlertRule) {
  if (Date.now() - lastDragEndAt < 250) return
  emit('edit', rule)
}

// ---- 标签辅助 ----
const OP_LABELS: Record<string, string> = { gt: '>', lt: '<', eq: '=' }
const opLabel = (op: string) => OP_LABELS[op] ?? op
const LEVEL_LABELS: Record<string, string> = { urgent: '紧急', important: '重要', info: '提示' }
const levelLabel = (l: string) => LEVEL_LABELS[l] ?? l
const levelClass = (l: string) =>
  l === 'urgent' ? 'is-urgent' : l === 'important' ? 'is-important' : 'is-info'
function siteName(siteId: number): string {
  const name = props.siteNames?.[siteId] ?? `站点 #${siteId}`
  return name.length > 18 ? `${name.slice(0, 18)}…` : name
}
function laneMeta(lane: Lane): string {
  if (lane.ghost) return lane.siteId == null ? '松开即改为适用全部站点' : '松开即改绑到此站点'
  return lane.siteId == null ? `兜底 · ${lane.rules.length} 条` : `${lane.rules.length} 条`
}
function shortTpl(r: AlertRule): string {
  const tpl = r.messageTpl?.trim()
  if (!tpl) return '默认文案'
  return tpl.length > 26 ? `${tpl.slice(0, 26)}…` : tpl
}
function stateLabel(r: AlertRule): string {
  if (r.enabled !== 1) return '已停用'
  return props.silencedIds?.has(r.id) ? '静默中 · 到期自动恢复' : '启用中'
}
</script>

<style scoped>
.rule-flow {
  --rf-wire: color-mix(in srgb, var(--text-muted) 78%, transparent);
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  margin-bottom: 16px;
  overflow: hidden;
}
.rf-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-base);
}
.rf-title {
  flex: none;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
}
.rf-sub {
  min-width: 0;
  overflow: hidden;
  font-size: 12px;
  color: var(--text-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rf-flex {
  flex: 1;
}
.rf-zoom {
  display: flex;
  flex: none;
  align-items: center;
  gap: 2px;
  margin-left: 12px;
}
.rf-zoom-val {
  min-width: 44px;
  text-align: center;
  font-size: 12px;
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
}

/* 画板点阵网格 */
.rf-canvas {
  position: relative;
  max-height: 560px;
  overflow: auto;
  overscroll-behavior: contain;
  background-color: var(--bg-sunken);
  background-image: radial-gradient(
    circle,
    color-mix(in srgb, var(--text-muted) 38%, transparent) 1px,
    transparent 1px
  );
  background-size: 20px 20px;
}
.rf-canvas.is-empty {
  background: var(--bg-card);
}
.rf-viewport {
  width: fit-content;
  min-width: 100%;
}
.rf-svg {
  display: block;
  margin: 0 auto;
  user-select: none;
}

/* 节点 */
.rf-node rect {
  fill: var(--bg-card);
  stroke: var(--border-strong);
  stroke-width: 1.5;
  filter: drop-shadow(0 1px 2px rgb(0 0 0 / 6%));
  transition: stroke 0.18s ease;
}
.rf-row.disabled .rf-node {
  opacity: 0.45;
}
.rf-node-kind {
  fill: var(--text-muted);
  font-size: 11px;
  letter-spacing: 0.08em;
}

/* 源节点 */
.rf-src rect {
  fill: color-mix(in srgb, var(--brand-600) 10%, var(--bg-card));
  stroke: color-mix(in srgb, var(--brand-600) 45%, transparent);
}
.rf-src-dot {
  fill: var(--brand-600);
}
.rf-src-label {
  fill: var(--brand-600);
  font-size: 14px;
  font-weight: 600;
}

/* 连线：中性灰；悬停/拖拽时整条路径（分支 → 条件 → 动作）高亮品牌色 */
.rf-wire {
  fill: none;
  stroke: var(--rf-wire);
  stroke-width: 1.5;
}
.rf-head,
.rf-junction,
.rf-conn {
  fill: var(--rf-wire);
}
.rf-src .rf-conn {
  fill: var(--brand-600);
}
.rf-row.disabled .rf-wire {
  stroke-dasharray: 4 4;
}
.rf-svg:not(.is-dragging) .rf-row:hover .rf-wire,
.rf-row.dragging .rf-wire {
  stroke: var(--brand-600);
}
.rf-svg:not(.is-dragging) .rf-row:hover :is(.rf-head, .rf-junction, .rf-conn),
.rf-row.dragging :is(.rf-head, .rf-junction, .rf-conn) {
  fill: var(--brand-600);
}
.rf-svg:not(.is-dragging) .rf-row:hover .rf-node rect:not(.rf-cond-tab) {
  stroke: var(--brand-600);
}
.rf-row.dragging .rf-wire {
  stroke-dasharray: 5 4;
}
.rf-row.dragging .rf-cond rect:not(.rf-cond-tab) {
  stroke: var(--brand-600);
  stroke-width: 2;
  filter: drop-shadow(0 8px 18px color-mix(in srgb, var(--brand-600) 30%, transparent));
}

/* 泳道 */
.rf-zone {
  fill: color-mix(in srgb, var(--text-muted) 5%, transparent);
  stroke: var(--border-base);
  stroke-dasharray: 6 4;
  transition: fill 0.15s ease, stroke 0.15s ease;
}
.rf-lane.is-ghost .rf-zone {
  fill: transparent;
}
.rf-lane.is-target .rf-zone {
  stroke: var(--brand-600);
  fill: color-mix(in srgb, var(--brand-600) 6%, transparent);
}
.rf-zone-label {
  fill: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
}
.rf-zone-meta {
  fill: var(--text-muted);
  font-weight: 400;
}
.rf-lane.is-ghost.is-target .rf-zone-meta {
  fill: var(--brand-600);
}

/* 插入指示线 */
.rf-insert {
  stroke: var(--brand-600);
  stroke-width: 2;
  stroke-linecap: round;
}

/* 条件节点 */
.rf-cond {
  cursor: grab;
  touch-action: none;
}
.rf-cond.no-write,
.rf-act {
  cursor: pointer;
}
.rf-cond:focus {
  outline: none;
}
.rf-cond:focus-visible rect:not(.rf-cond-tab) {
  stroke: var(--brand-600);
  stroke-width: 2.5;
}
.rf-svg.is-dragging,
.rf-svg.is-dragging .rf-cond {
  cursor: grabbing;
}
.rf-cond-tab {
  stroke: none !important;
  filter: none !important;
}
.rf-row.is-urgent .rf-cond-tab { fill: var(--danger-500); }
.rf-row.is-important .rf-cond-tab { fill: var(--warning-500); }
.rf-row.is-info .rf-cond-tab { fill: var(--info-500); }
.rf-expr {
  fill: var(--text-primary);
  font-size: 16px;
  font-weight: 650;
  font-family: var(--font-num, inherit);
}
.rf-sub-line {
  fill: var(--text-muted);
  font-size: 11px;
}

/* 动作节点 */
.rf-act-level {
  font-size: 13px;
  font-weight: 650;
}
.rf-row.is-urgent .rf-act-level { fill: var(--danger-text); }
.rf-row.is-important .rf-act-level { fill: var(--warning-text); }
.rf-row.is-info .rf-act-level { fill: var(--info-text); }
.rf-tpl {
  fill: var(--text-secondary);
  font-size: 12px;
}
</style>
