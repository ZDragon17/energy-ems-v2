<template>
  <PageContainer>
    <template #title>一次图设计器</template>
    <template #description>拖拽图元绘制电气主接线 · 绑定遥测/遥信点位 · 发布后运行页联动</template>

    <div class="ol-designer">
      <div class="panel">
        <el-form size="small" label-width="60px">
          <el-form-item label="站点">
            <el-select v-model="siteId" style="width: 100%" @change="onSiteChange">
              <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="图">
            <el-select v-model="diagramId" style="width: 100%" placeholder="选择/新建" @change="onDiagramChange">
              <el-option v-for="d in diagrams" :key="d.id" :label="d.name" :value="d.id" />
            </el-select>
          </el-form-item>
        </el-form>

        <h4>图元库（点击添加）</h4>
        <div class="palette">
          <el-button v-for="t in OL_NODE_TYPES" :key="t" size="small" class="palette-btn" @click="addNode(t)">
            {{ typeLabel(t) }}
          </el-button>
        </div>

        <template v-if="selected">
          <h4>选中图元</h4>
          <el-form size="small" label-width="60px">
            <el-form-item label="名称">
              <el-input v-model="selected.label" />
            </el-form-item>
            <el-form-item v-for="(b, bi) in selected.bindings" :key="bi" :label="bi === 0 ? '绑定' : ''">
              <el-input v-model="b.metric" placeholder="指标名" style="width: 120px" />
              <el-select v-model="b.role" style="width: 86px; margin-left: 4px">
                <el-option label="数值" value="value" />
                <el-option label="遥信" value="status" />
              </el-select>
              <el-button text type="danger" size="small" @click="selected.bindings.splice(bi, 1)">删</el-button>
            </el-form-item>
            <el-button size="small" text type="primary" @click="selected.bindings.push({ metric: '', role: 'value' })">
              + 添加绑定
            </el-button>
            <el-form-item label="连线">
              <el-select v-model="linkTarget" style="width: 100%" placeholder="连线到…" @change="addLink">
                <el-option v-for="n in (svg?.nodes ?? []).filter((x) => x.id !== selected?.id)" :key="n.id"
                           :label="n.label || n.id" :value="n.id" />
              </el-select>
            </el-form-item>
            <el-button size="small" type="danger" plain style="width: 100%" @click="removeSelected">删除图元</el-button>
          </el-form>
        </template>

        <div class="actions">
          <el-button size="small" :disabled="!diagramId" @click="onReset">还原发布版</el-button>
          <el-button size="small" type="primary" :loading="saving" @click="onSave">保存草稿</el-button>
          <el-button size="small" type="success" :loading="publishing" @click="onPublish">发布</el-button>
        </div>
        <p class="hint">拖动图元摆放 · 点选图元编辑绑定与连线 · 发布后「一次图运行」页联动</p>
      </div>

      <div ref="viewportRef" class="viewport">
        <div class="canvas-wrap" :style="{ width: OL_CANVAS_W * scale + 'px', height: OL_CANVAS_H * scale + 'px' }">
          <div :style="{ transform: `scale(${scale})`, transformOrigin: 'top left' }">
            <div v-if="!svg || !svg.nodes.length" class="canvas-empty">
              点击左侧图元库添加图元开始绘制（保存时会提示命名）
            </div>
            <OneLineRenderer
              v-if="svg"
              :svg="svg"
              :width="OL_CANVAS_W"
              :height="OL_CANVAS_H"
              :selected-id="selected?.id"
              @node-click="onNodeClick"
              @canvas-click="selectedId = undefined"
            />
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
import OneLineRenderer from '@/components/oneline/OneLineRenderer.vue'
import { pickPreferredSiteId } from '@/composables/usePreferredSite'
import {
  createOneLineDiagram,
  getOneLineDiagram,
  listOneLineDiagrams,
  OL_CANVAS_H,
  OL_CANVAS_W,
  OL_NODE_TYPES,
  parseOlSvg,
  publishOneLine,
  resetOneLineToPublished,
  saveOneLineSvg,
  type OlNode,
  type OlNodeType,
  type OlSvg,
  type OneLineDiagram
} from '@/api/oneLine'
import { listSites, type Site } from '@/api/site'

const TYPE_LABELS: Record<OlNodeType, string> = {
  busbar: '母线',
  breaker: '断路器',
  disconnector: '隔离开关',
  transformer: '变压器',
  load: '负荷',
  pv: '光伏',
  storage: '储能',
  meter: '电表'
}
function typeLabel(t: OlNodeType) {
  return TYPE_LABELS[t] ?? t
}

const sites = ref<Site[]>([])
const siteId = ref<number>()
const diagrams = ref<OneLineDiagram[]>([])
const diagramId = ref<number>()
const svg = ref<OlSvg | null>(null)
const selectedId = ref<string>()
const linkTarget = ref<string>()
const saving = ref(false)
const publishing = ref(false)

const selected = computed(() => svg.value?.nodes.find((n) => n.id === selectedId.value) ?? null)

listSites({ pageNum: 1, pageSize: 100 })
  .then(async (res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    // 默认落点挑「有已发布图」的站点（与运行页一致，打开设计器先看到真实图）
    if (rows.length && !siteId.value) {
      siteId.value = await pickPreferredSiteId(rows.map((r) => r.id))
    }
  })
  .catch(() => {})

watch(siteId, () => {
  // 站点异步加载完成/切换后重载图列表（onMounted 早于 sites 请求返回）
  diagramId.value = undefined
  svg.value = null
  if (siteId.value) void loadDiagrams()
})

async function loadDiagrams() {
  if (!siteId.value) return
  diagrams.value = (await listOneLineDiagrams(siteId.value)) ?? []
  if (!diagrams.value.some((d) => d.id === diagramId.value)) {
    diagramId.value = diagrams.value[0]?.id
  }
  await onDiagramChange()
}

function onSiteChange() {
  diagramId.value = undefined
  svg.value = null
  void loadDiagrams()
}

async function onDiagramChange() {
  if (!diagramId.value) {
    svg.value = null
    return
  }
  const d = await getOneLineDiagram(diagramId.value)
  svg.value = parseOlSvg(d.svgJson) ?? { nodes: [], links: [] }
}

function addNode(t: OlNodeType) {
  if (!svg.value) {
    svg.value = { nodes: [], links: [] }
  }
  const n: OlNode = {
    id: 'n' + Date.now(),
    type: t,
    x: 100 + ((svg.value.nodes.length * 60) % 600),
    y: 100 + ((svg.value.nodes.length * 60) % 400),
    label: typeLabel(t),
    bindings: []
  }
  svg.value.nodes.push(n)
  selectedId.value = n.id
}

function onNodeClick(node: OlNode, e: PointerEvent) {
  selectedId.value = node.id
  // 用真实 Pointer 事件起拖（复审 P1-3：合成事件 clientX=0 会让图元跳变；选中即注册 window
  // 监听会让未按键的鼠标移动拖走图元）
  const startX = e.clientX
  const startY = e.clientY
  const origX = node.x
  const origY = node.y
  const move = (ev: PointerEvent) => {
    node.x = Math.max(0, Math.min(OL_CANVAS_W - 160, origX + (ev.clientX - startX) / scale.value))
    node.y = Math.max(0, Math.min(OL_CANVAS_H - 100, origY + (ev.clientY - startY) / scale.value))
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

function addLink(targetId: string) {
  if (!svg.value || !selected.value || !targetId) return
  svg.value.links.push({ from: selected.value.id, to: targetId })
  linkTarget.value = undefined
}

function removeSelected() {
  if (!svg.value || !selected.value) return
  const id = selected.value.id
  svg.value.nodes = svg.value.nodes.filter((n) => n.id !== id)
  svg.value.links = svg.value.links.filter((l) => l.from !== id && l.to !== id)
  selectedId.value = undefined
}

// 拖动：真实 Pointer 事件驱动（见 onNodeClick），无需 watch + 合成事件
async function ensureDiagram(): Promise<boolean> {
  if (diagramId.value) return true
  if (!siteId.value || !svg.value) return false
  const name = await ElMessageBox.prompt('为这张图命名', '新建一次图', {
    inputPattern: /.+/,
    inputErrorMessage: '名称不能为空'
  })
  const d = await createOneLineDiagram(siteId.value, name.value, JSON.stringify(svg.value))
  diagramId.value = d.id
  await loadDiagrams()
  return true
}

async function onSave() {
  if (!svg.value) return
  saving.value = true
  try {
    if (!(await ensureDiagram())) return
    await saveOneLineSvg(diagramId.value!, JSON.stringify(svg.value))
    ElMessage.success('草稿已保存')
  } finally {
    saving.value = false
  }
}

async function onPublish() {
  if (!svg.value) return
  publishing.value = true
  try {
    if (!(await ensureDiagram())) return
    await saveOneLineSvg(diagramId.value!, JSON.stringify(svg.value))
    await publishOneLine(diagramId.value!)
    ElMessage.success('已发布，运行页生效')
  } finally {
    publishing.value = false
  }
}

async function onReset() {
  if (!diagramId.value) return
  await ElMessageBox.confirm('把草稿还原为最近发布版本？', '确认', { type: 'warning' })
  const d = await resetOneLineToPublished(diagramId.value)
  svg.value = parseOlSvg(d.svgJson)
  ElMessage.success('已还原')
}

// ---- 画布缩放 ----
const viewportRef = ref<HTMLElement>()
const scale = ref(1)
function fitScale() {
  if (viewportRef.value) {
    scale.value = Math.min(
      viewportRef.value.clientWidth / OL_CANVAS_W,
      viewportRef.value.clientHeight / OL_CANVAS_H
    )
  }
}

onMounted(() => {
  fitScale()
  window.addEventListener('resize', fitScale)
  // 首屏加载（复审 P2-7：程序化赋值 siteId 不触发 @change，需显式加载）
  void loadDiagrams()
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', fitScale)
})

defineExpose({ loadDiagrams })
</script>

<style scoped>
.ol-designer {
  display: flex;
  gap: 16px;
  height: calc(100vh - 200px);
  min-height: 560px;
}
.panel {
  width: 250px;
  flex: 0 0 250px;
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: 8px;
  padding: 12px;
  overflow: auto;
}
.panel h4 {
  margin: 10px 0 6px;
}
.palette {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.palette-btn {
  width: calc(50% - 3px);
  margin: 0;
}
.actions {
  border-top: 1px solid var(--border-base);
  padding-top: 8px;
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.hint {
  font-size: 12px;
  color: var(--text-secondary, #909399);
  margin-top: 8px;
}
.viewport {
  flex: 1;
  overflow: auto;
  background: #0b1626;
  border: 1px solid var(--border-base);
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.canvas-wrap {
  overflow: hidden;
}
.canvas-empty {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #5a7ea6;
  font-size: 15px;
  pointer-events: none;
}
</style>
