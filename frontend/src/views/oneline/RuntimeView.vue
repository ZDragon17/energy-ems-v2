<template>
  <PageContainer>
    <template #title>一次图运行</template>
    <template #description>站点电气主接线实时状态 · 遥信变色 / 遥测数值 · SSE 刷新</template>

    <el-card shadow="never">
      <div class="toolbar">
        <!-- 复审 F-1：站点切换统一由 watch(siteId) 驱动（@change 与 v-model 同 tick 双发已清理） -->
        <el-select v-model="siteId" placeholder="站点" style="width: 200px">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-select v-model="diagramId" placeholder="一次图" style="width: 220px" :disabled="!diagrams.length" @change="loadPublished">
          <el-option v-for="d in diagrams" :key="d.id" :label="d.name" :value="d.id" />
        </el-select>
        <span class="pub-badge">{{ published ? '已发布' : '未发布（显示草稿预览）' }}</span>
      </div>

      <div ref="viewportRef" class="viewport">
        <div v-if="svg" class="canvas-wrap">
          <OneLineRenderer
            :svg="svg"
            :width="OL_CANVAS_W"
            :height="OL_CANVAS_H"
            fit-content
            :values="values"
            :status-by-node="statusByNode"
          />
        </div>
        <el-empty v-else-if="!loading" description="该站点暂无一次图">
          <el-button type="primary" @click="$router.push('/oneline')">去一次图设计器创建</el-button>
        </el-empty>
      </div>
    </el-card>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import OneLineRenderer from '@/components/oneline/OneLineRenderer.vue'
import { usePolling } from '@/composables/usePageData'
import { pickPreferredSiteId } from '@/composables/usePreferredSite'
import request from '@/api/request'
import { subscribeRealtime } from '@/api/realtime'
import {
  getOneLineDiagram,
  listOneLineDiagrams,
  OL_CANVAS_H,
  OL_CANVAS_W,
  parseOlSvg,
  type OlNode,
  type OlSvg,
  type OneLineDiagram
} from '@/api/oneLine'
import { listSites, type Site } from '@/api/site'

const sites = ref<Site[]>([])
const siteId = ref<number>()
const diagrams = ref<OneLineDiagram[]>([])
const diagramId = ref<number>()
const svg = ref<OlSvg | null>(null)
const published = ref(false)
const loading = ref(false)

/** metric 绑定键（nodeId:metric）→ 实时值；statusByNode：节点遥信分合（复审 P1-1：status 绑定此前从不取数） */
const values = ref<Record<string, number | string | null>>({})
const statusByNode = ref<Record<string, string>>({})
/** in-flight 去重（复审 P1-2：SSE tick ~1s + 60s 轮询叠加会放大请求） */
let valuesInFlight = false

listSites({ pageNum: 1, pageSize: 100 })
  .then(async (res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    // 默认落点挑「有已发布图」的站点（站点列表按创建倒序，最新建的常是空白站）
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
  await loadPublished()
}

async function loadPublished() {
  if (!diagramId.value) {
    svg.value = null
    return
  }
  loading.value = true
  try {
    const d = await getOneLineDiagram(diagramId.value)
    published.value = !!d.publishedJson
    svg.value = parseOlSvg(d.publishedJson ?? d.svgJson)
    await loadValues()
  } finally {
    loading.value = false
  }
}

/**
 * 拉站点设备最新读数并按绑定键映射。
 * 取数策略（复审 P1-2 修正）：限定当前站点（后端按可见站点过滤，不传会取到
 * 其他站点同名设备的读数）；每台设备一次 /devices/{id}/state（站点 200 上限），
 * Promise.all 并发，不再串行 N+1。绑定无 deviceId，v1 取值口径=按设备 id 升序
 * 第一个上报该指标的设备（确定性；多设备聚合口径为后续迭代）。status 绑定
 * 同样回填并派生遥信分合。
 */
async function loadValues() {
  if (!svg.value || !siteId.value || valuesInFlight) return
  valuesInFlight = true
  try {
    const devices = await request.get<unknown, Array<{ id: number; sn: string }>>('/devices', {
      params: { siteId: siteId.value }
    })
    const rows = (Array.isArray(devices) ? devices : []).sort((a, b) => a.id - b.id)
    const nodes: OlNode[] = svg.value?.nodes ?? []
    // 实时状态端点：GET /devices/{id}/state → Redis Hash {metric: value} 扁平结构
    const states = await Promise.all(
      rows.map(async (dev) => {
        try {
          return { dev, metrics: await request.get<unknown, Record<string, number | null>>(`/devices/${dev.id}/state`) }
        } catch {
          return { dev, metrics: undefined } // 单设备失败不中断
        }
      })
    )
    const map: Record<string, number | string | null> = {}
    const statusMap: Record<string, string> = {}
    const taken = new Set<string>() // metric 首个上报设备占用（确定性）
    for (const { metrics } of states) {
      if (!metrics) continue
      for (const node of nodes) {
        for (const b of node.bindings) {
          const v = metrics[b.metric]
          if (v == null) continue
          const key = node.id + ':' + b.metric
          if (b.role === 'value' && !taken.has(key)) {
            taken.add(key)
            map[key] = v
          } else if (b.role === 'status') {
            map[key] = v
            statusMap[node.id] = Number(v) > 0 ? 'closed' : 'open'
          }
        }
      }
    }
    values.value = map
    statusByNode.value = statusMap
  } catch {
    /* 设备接口失败：数值占位 -- */
  } finally {
    valuesInFlight = false
  }
}

function onResize() {
  fitScale()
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
  window.addEventListener('resize', onResize)
  // 首屏加载（复审 P2-7：程序化赋值 siteId 不触发 @change）
  void loadDiagrams()
})

usePolling(() => void loadValues(), 60_000)
// 复审 PF-07：tick 节流到 ≥5s——原每 tick 触发 (N+1) 请求（全量设备列表 + 逐台 state），
// N 设备站点 = (N+1) req/s 的前端风暴；valuesInFlight 只防重叠不限频
let lastTickLoad = 0
const offRealtime = subscribeRealtime((event) => {
  if (event !== 'telemetry.tick') return
  const now = Date.now()
  if (now - lastTickLoad < 5000) return
  lastTickLoad = now
  void loadValues()
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  offRealtime()
})
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
}
.pub-badge {
  font-size: 12px;
  color: var(--text-secondary, #909399);
}
.viewport {
  margin-top: 12px;
  height: calc(100vh - 260px);
  min-height: 420px;
  overflow: auto;
  background: #0b1626;
  border: 1px solid var(--border-base);
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.canvas-wrap {
  width: 100%;
  height: 100%;
}
</style>
