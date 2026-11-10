<template>
  <PageContainer>
    <template #title>大屏设计器</template>
    <template #description>拖拽布局 1920×1080 大屏卡片 · 草稿保存 / 发布生效</template>

    <div class="designer">
      <!-- 左侧：卡片palette + 选中卡属性 -->
      <div class="panel">
        <h4>添加卡片</h4>
        <el-button
          v-for="t in addableTypes"
          :key="t"
          size="small"
          class="palette-btn"
          @click="addCard(t)"
        >
          {{ typeLabel(t) }}
        </el-button>
        <div v-if="selected" class="props">
          <h4>选中卡片</h4>
          <el-form size="small" label-width="64px">
            <el-form-item label="标题">
              <el-input v-model="selected.title" />
            </el-form-item>
            <el-form-item v-if="selected.type === 'cptrend'" label="站点">
              <el-select v-model="selected.opts!.siteId" style="width: 100%">
                <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="selected.type === 'cptrend'" label="点位">
              <el-select v-model="selected.opts!.code" style="width: 100%">
                <el-option
                  v-for="p in points"
                  :key="p.code"
                  :label="`${p.name} (${p.code})`"
                  :value="p.code"
                  :disabled="p.enabled !== 1"
                />
              </el-select>
            </el-form-item>
            <el-button size="small" type="danger" plain style="width: 100%" @click="removeCard">
              删除卡片
            </el-button>
          </el-form>
        </div>
        <div class="actions">
          <el-button size="small" @click="resetDraft">还原草稿</el-button>
          <el-button size="small" type="primary" :loading="saving" @click="onSaveDraft">保存草稿</el-button>
          <el-button size="small" type="success" :loading="publishing" @click="onPublish">发布</el-button>
        </div>
        <p class="hint">拖动卡片移动 · 右下角拖拽缩放 · 发布后大屏生效</p>
      </div>

      <!-- 画布：1920×1080 等比缩放 -->
      <div ref="viewportRef" class="viewport">
        <!-- 外层按缩放后尺寸占位（参与 flex 居中）；内层 scale 不改变布局，故需占位层 -->
        <div
          class="canvas-holder"
          :style="{ width: CANVAS_W * scale + 'px', height: CANVAS_H * scale + 'px' }"
        >
          <div
            class="canvas"
            :style="{
              transform: `scale(${scale})`,
              transformOrigin: 'top left',
              width: CANVAS_W + 'px',
              height: CANVAS_H + 'px'
            }"
          >
            <div
              v-for="card in cards"
              :key="card.id"
              class="design-card"
              :class="{ selected: selectedId === card.id }"
              :style="{
                left: card.x + 'px',
                top: card.y + 'px',
                width: card.w + 'px',
                height: card.h + 'px'
              }"
              @pointerdown.stop="onCardPointerDown(card, $event)"
            >
              <span class="card-title">{{ card.title }}</span>
              <span class="card-type">{{ typeLabel(card.type) }}</span>
              <span
                class="resize-handle"
                @pointerdown.stop="onResizePointerDown(card, $event)"
              />
            </div>
          </div>
        </div>
      </div>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import { listSites, type Site } from '@/api/site'
import { listComputedPoints, type ComputedPoint } from '@/api/computedPoint'
import {
  CANVAS_H,
  CANVAS_W,
  CARD_TYPES,
  SINGLETON_TYPES,
  getDefaultDashboard,
  parseDraft,
  publishDashboard,
  saveDashboardDraft,
  type DashCard,
  type DashCardType
} from '@/api/dashboardConfig'

/**
 * 大屏设计器 v1（自研 Pointer 拖拽，RuleFlow 同源经验，无第三方依赖）：
 * 画布 1920×1080 等比缩放；卡片拖动/右下角缩放/属性编辑；
 * 草稿保存 + 发布两态（后端校验类型白名单与坐标边界）。
 */

const TYPE_LABELS: Record<DashCardType, string> = {
  'power-curve': '实时功率',
  composition: '峰平谷构成',
  ranking: '收益排行',
  soc: '储能 SOC',
  load: '变压器负荷',
  kpi: '今日收益',
  alerts: '实时告警',
  cptrend: '虚拟点位趋势'
}
function typeLabel(t: DashCardType) {
  return TYPE_LABELS[t] ?? t
}

const cards = ref<DashCard[]>([])
const configId = ref<number>()
const selectedId = ref<string>()
const selected = computed(() => cards.value.find((c) => c.id === selectedId.value) ?? null)
const saving = ref(false)
const publishing = ref(false)

const sites = ref<Site[]>([])
const points = ref<ComputedPoint[]>([])
const cptSiteId = ref<number>()

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length) {
      cptSiteId.value = rows[0].id
    }
  })
  .catch(() => {})

// 点位随选中 cptrend 卡的站点加载（复审 P2-4：原全局 cptSiteId 与卡片脱钩、首卡无法添加）
watch(
  () => selected.value?.opts?.siteId,
  (v) => {
    if (v) {
      listComputedPoints(v).then((r) => (points.value = r ?? [])).catch(() => (points.value = []))
    }
  },
  { immediate: true }
)

// 全量校验所有 cptrend 卡（R105：只查 selected 会让未选中的未绑定卡漏到后端 400，
// 且后端报错不指明哪张卡，多卡场景用户无法定位）
const cptMissingCards = computed(() =>
  cards.value.filter((c) => c.type === 'cptrend' && (!c.opts?.siteId || !c.opts?.code))
)

// cptrend 支持多张（不同点位），内置 7 类一张即可（复审 P2-4 的根因之一：
// 此前只遍历 SINGLETON_TYPES，cptrend 根本不在候选里，永远无法添加）
const addableTypes = computed(() =>
  CARD_TYPES.filter(
    (t) => t === 'cptrend' || !cards.value.some((c) => c.type === t)
  )
)

function addCard(t: DashCardType) {
  const card: DashCard = {
    id: 'c' + Date.now(),
    type: t,
    title: typeLabel(t),
    x: 100 + ((cards.value.length * 40) % 800),
    y: 100 + ((cards.value.length * 40) % 500),
    w: 480,
    h: 300
  }
  if (t === 'cptrend') {
    card.opts = { siteId: cptSiteId.value, code: points.value[0]?.code }
  }
  cards.value.push(card)
  selectedId.value = card.id
}

function removeCard() {
  if (!selected.value) return
  cards.value = cards.value.filter((c) => c.id !== selected.value!.id)
  selectedId.value = undefined
}

// ---- Pointer 拖拽（移动/缩放），RuleFlow 同源模式 ----
let drag: { mode: 'move' | 'resize'; card: DashCard; startX: number; startY: number; origX: number; origY: number; origW: number; origH: number } | null = null

function onCardPointerDown(card: DashCard, e: PointerEvent) {
  selectedId.value = card.id
  drag = { mode: 'move', card, startX: e.clientX, startY: e.clientY, origX: card.x, origY: card.y, origW: card.w, origH: card.h }
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
}

function onResizePointerDown(card: DashCard, e: PointerEvent) {
  selectedId.value = card.id
  drag = { mode: 'resize', card, startX: e.clientX, startY: e.clientY, origX: card.x, origY: card.y, origW: card.w, origH: card.h }
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
}

function onPointerMove(e: PointerEvent) {
  if (!drag) return
  // 除以 scale：画布等比缩放后鼠标位移 ≠ 画布位移（复审 P2-8，否则缩放视图下拖动"飞"）
  const dx = (e.clientX - drag.startX) / scale.value
  const dy = (e.clientY - drag.startY) / scale.value
  if (drag.mode === 'move') {
    drag.card.x = Math.max(0, Math.min(CANVAS_W - drag.card.w, drag.origX + dx))
    drag.card.y = Math.max(72, Math.min(CANVAS_H - drag.card.h, drag.origY + dy)) // 72 = 头部高度
  } else {
    drag.card.w = Math.max(160, Math.min(CANVAS_W - drag.card.x, drag.origW + dx))
    drag.card.h = Math.max(120, Math.min(CANVAS_H - drag.card.y, drag.origH + dy))
  }
}

function onPointerUp() {
  drag = null
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
}

// ---- 草稿/发布 ----
function loadDraft() {
  getDefaultDashboard()
    .then((config) => {
      if (!config?.id) return
      configId.value = config.id
      const layout = parseDraft(config)
      if (layout) {
        cards.value = layout.cards
      }
    })
    .catch(() => ElMessage.warning('看板配置加载失败，仅可编辑'))
}

/** 还原草稿：丢弃当前未保存布局，从服务端草稿重载——不可撤销，必须先确认（R63 实测） */
async function resetDraft() {
  try {
    await ElMessageBox.confirm(
      '将丢弃当前所有未保存的布局修改，并从最近一次保存的草稿重新加载。此操作不可撤销。',
      '还原草稿',
      { type: 'warning', confirmButtonText: '还原', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  configId.value = undefined
  cards.value = []
  selectedId.value = undefined
  loadDraft()
}

async function onSaveDraft() {
  if (cptMissingCards.value.length) {
    ElMessage.warning(`虚拟点位卡片须先选择站点与点位：${cptMissingCards.value.map((c) => `「${c.title}」`).join('、')}`)
    return
  }
  if (!configId.value) {
    ElMessage.warning('无看板配置（种子缺失）')
    return
  }
  saving.value = true
  try {
    await saveDashboardDraft(configId.value, JSON.stringify({ cards: cards.value }))
    ElMessage.success('草稿已保存')
  } finally {
    saving.value = false
  }
}

async function onPublish() {
  if (cptMissingCards.value.length) {
    ElMessage.warning(`虚拟点位卡片须先选择站点与点位：${cptMissingCards.value.map((c) => `「${c.title}」`).join('、')}`)
    return
  }
  if (!configId.value) {
    ElMessage.warning('无看板配置（种子缺失）')
    return
  }
  publishing.value = true
  try {
    await saveDashboardDraft(configId.value, JSON.stringify({ cards: cards.value }))
    await publishDashboard(configId.value)
    ElMessage.success('已发布，大屏生效')
  } finally {
    publishing.value = false
  }
}

// ---- 画布缩放：ResizeObserver 监听容器实际尺寸 ----
// （onMounted 时 flex 布局可能未完成，clientWidth=0 会导致 scale 异常、卡片越界）
const viewportRef = ref<HTMLElement>()
const scale = ref(1)
function fitScale() {
  const el = viewportRef.value
  if (!el || !el.clientWidth) return
  scale.value = Math.min(el.clientWidth / CANVAS_W, el.clientHeight / CANVAS_H)
}

let resizeObserver: ResizeObserver | undefined
onMounted(() => {
  loadDraft()
  fitScale()
  resizeObserver = new ResizeObserver(fitScale)
  if (viewportRef.value) resizeObserver.observe(viewportRef.value)
  window.addEventListener('resize', fitScale)
})
onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  window.removeEventListener('resize', fitScale)
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
})
</script>

<style scoped>
.designer {
  display: flex;
  gap: 16px;
  height: calc(100vh - 200px);
  min-height: 520px;
}
.panel {
  width: 240px;
  flex: 0 0 240px;
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: 8px;
  padding: 12px;
  overflow: auto;
}
.panel h4 {
  margin: 8px 0;
}
.palette-btn {
  width: 100%;
  margin: 0 0 8px;
  justify-content: flex-start;
}
.props {
  border-top: 1px solid var(--border-base);
  padding-top: 8px;
}
.actions {
  border-top: 1px solid var(--border-base);
  padding-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.hint {
  font-size: 12px;
  color: var(--text-secondary, #909399);
}
.viewport {
  flex: 1;
  overflow: hidden;
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.canvas {
  position: relative;
  flex-shrink: 0;
  background: #0b1626;
  background-image:
    linear-gradient(rgba(79, 195, 247, 0.08) 1px, transparent 1px),
    linear-gradient(90deg, rgba(79, 195, 247, 0.08) 1px, transparent 1px);
  background-size: 48px 48px;
  border-radius: 4px;
}
.design-card {
  position: absolute;
  background: rgba(79, 195, 247, 0.06);
  border: 1px solid rgba(79, 195, 247, 0.4);
  border-radius: 6px;
  cursor: move;
  user-select: none;
  display: flex;
  flex-direction: column;
  padding: 10px;
}
.design-card.selected {
  border-color: #ffd54f;
  box-shadow: 0 0 0 2px rgba(255, 213, 79, 0.4);
}
.card-title {
  color: #e3f2fd;
  font-size: 15px;
  font-weight: 600;
}
.card-type {
  color: #5a7ea6;
  font-size: 12px;
  margin-top: 4px;
}
.resize-handle {
  position: absolute;
  right: 2px;
  bottom: 2px;
  width: 16px;
  height: 16px;
  cursor: nwse-resize;
  border-right: 3px solid #4fc3f7;
  border-bottom: 3px solid #4fc3f7;
  border-radius: 2px;
}
</style>
