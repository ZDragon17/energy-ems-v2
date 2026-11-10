<template>
  <div class="strategy-panel">
    <div class="panel-head">
      <div class="panel-title-wrap">
        <span class="panel-title">策略配置</span>
        <span class="panel-sub">选择模式后确认发布站点策略；设备侧执行不在此面板回读，状态以设备指令确认为准</span>
      </div>
      <el-select
        v-model="deviceId"
        placeholder="选择储能设备"
        style="width: 240px"
        :loading="loadingDevices"
        :disabled="dispatching"
      >
        <el-option v-for="d in pcsDevices" :key="d.id" :label="d.name" :value="d.id" />
      </el-select>
    </div>

    <!-- 读取失败 ≠ 未发布：给重试入口，避免管理员误以为无策略而重复发布（Opus 终审 P2） -->
    <div v-if="loadFailed" class="load-failed">
      <span>当前策略配置读取失败，显示的「当前配置」可能不准确</span>
      <el-button size="small" type="primary" plain :loading="loadingStrategy" @click="loadCurrentStrategy">
        重试
      </el-button>
    </div>

    <div class="mode-grid">
      <button
        v-for="m in MODES"
        :key="m.mode"
        type="button"
        class="mode-card"
        :class="{
          active: current === m.mode,
          selected: selected === m.mode && current !== m.mode,
          disabled: !isAdmin || dispatching || loadingStrategy
        }"
        :disabled="!isAdmin || dispatching || loadingStrategy"
        @click="pick(m.mode)"
      >
        <span class="mode-icon" :class="{ active: current === m.mode || selected === m.mode }">
          <el-icon :size="20"><component :is="m.icon" /></el-icon>
        </span>
        <span class="mode-text">
          <span class="mode-name">
            {{ m.name }}
            <span v-if="current === m.mode" class="mode-badge">当前配置</span>
          </span>
          <span class="mode-desc">{{ m.desc }}</span>
        </span>
        <el-icon v-if="selected === m.mode && current !== m.mode" class="mode-check" :size="16">
          <CircleCheckFilled />
        </el-icon>
      </button>
    </div>

    <!-- 两步确认条：选中即出现，防止误触直接改写站点策略配置 -->
    <transition name="confirm-bar">
      <div v-if="selected && selected !== current" class="confirm-bar">
        <span class="confirm-text">
          将对 <b>{{ currentDeviceName }}</b> 发布「<b>{{ selectedName }}</b>」策略
        </span>
        <span class="confirm-actions">
          <el-button size="small" @click="selected = undefined">取消</el-button>
          <el-button size="small" type="primary" :loading="dispatching" @click="confirmDispatch">
            确认发布
          </el-button>
        </span>
      </div>
    </transition>

    <el-alert
      v-if="!isAdmin"
      title="策略配置仅管理员可修改，当前为只读模式"
      type="info"
      :closable="false"
      show-icon
      style="margin-top: 14px"
    />

    <div class="meta-grid">
      <div class="meta-item">
        <span class="k">目标设备</span>
        <span class="v">{{ currentDeviceName }}</span>
      </div>
      <div class="meta-item">
        <span class="k">发布状态</span>
        <span class="v">
          <span class="status-dot" :class="statusTone" />{{ statusText }}
        </span>
      </div>
      <div class="meta-item">
        <span class="k">当前版本</span>
        <span class="v num">{{ strategyMeta ? `v${strategyMeta.versionNo ?? '-'}` : '--' }}</span>
      </div>
      <div class="meta-item">
        <span class="k">生效时间</span>
        <span class="v num">{{ fmtTime(strategyMeta?.updateTime, true) }}</span>
      </div>
      <div class="meta-item">
        <span class="k">策略状态</span>
        <span class="v">{{ STATUS_LABELS[strategyMeta?.status || ''] || strategyMeta?.status || '--' }}</span>
      </div>
      <div class="meta-item">
        <span class="k">灰度比例</span>
        <span class="v num">{{ strategyMeta?.canaryPct == null ? '--' : `${strategyMeta.canaryPct}%` }}</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { updateStrategy, listDevices, type StrategyMode } from '@/api/device'
import { listProducts } from '@/api/product'
import { useUserStore } from '@/stores/user'
import { fmtTime } from '@/utils/format'

/**
 * 策略配置面板：储能策略页与光储充-储能管理页共用。
 * 修复旧实现写死 deviceId=1 的越权隐患：设备由用户从 PCS 列表中选择。
 * 切换设备时经 GET /api/devices/{id}/strategy 回显当前配置记录；接口不可用时静默保持"未发布"。
 * 交互（本版改造）：点选模式 → 底部确认条二次确认 → 才真正发布；
 * 「当前配置」高亮始终来自后端回读（current），不回读设备执行状态；选中态（selected）仅是本地暂存。
 */
const MODES: Array<{ mode: StrategyMode; name: string; desc: string; icon: string }> = [
  { mode: 'STANDARD_ARBITRAGE', name: '标准套利', desc: '峰谷价差自动充放电', icon: 'TrendCharts' },
  { mode: 'DEMAND_PROTECTION', name: '需量保护', desc: '削峰填谷，控制最大需量', icon: 'Warning' },
  { mode: 'BACKUP_POWER', name: '备用电源', desc: '市电中断时自动切换', icon: 'SwitchButton' },
  { mode: 'CHARGE_FIRST', name: '充电优先', desc: '优先满充，保障备电', icon: 'Lightning' }
]

/** dispatch_strategy.status 枚举中文映射（V9：draft/canary/active/retired） */
const STATUS_LABELS: Record<string, string> = {
  draft: '草稿',
  canary: '灰度中',
  active: '已生效',
  retired: '已退役'
}

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const deviceId = ref<number>()
const pcsDevices = ref<{ id: number; name: string }[]>([])
const loadingDevices = ref(false)
// 未读取到设备当前策略前不高亮任何模式
const current = ref<StrategyMode>()
/** 策略读取失败（非 404 的 HTTP 错误/网络异常）：与「未发布」是两种状态，展示重试入口 */
const loadFailed = ref(false)
/** 当前策略回读进行中：期间禁用模式卡，防止在 unknown 生效态上误选 */
const loadingStrategy = ref(false)

/** 用户已点选但未确认发布的模式（两步确认交互的暂存态） */
const selected = ref<StrategyMode>()
const statusText = ref('未发布')
const dispatching = ref(false)

interface StrategyMeta {
  modeName?: string
  versionNo?: number
  /** active / history 等（dispatch_strategy.status） */
  status?: string
  /** 灰度比例 0-100（dispatch_strategy.canary_pct） */
  canaryPct?: number
  updateTime?: string
}
interface StrategyCurrent extends StrategyMeta {
  mode: string
}
const strategyMeta = ref<StrategyMeta | null>(null)

const selectedName = computed(() => MODES.find((m) => m.mode === selected.value)?.name ?? '')
const statusTone = computed(() =>
  statusText.value === '已发布' ? 'success' : statusText.value === '发布失败' ? 'danger' : 'idle'
)

/**
 * 拉取设备当前生效策略（GET /api/devices/{id}/strategy）。
 * 用 fetch 直连而非共享 axios 实例：避免拦截器对 404 弹错误 toast。
 * 状态三分（Opus 终审 P2）：读取失败（非 404 错误/网络异常）显式报错可重试；
 * 404/空数据才是「未发布」（平台配置记录）；有记录即「当前配置」，均为平台配置状态，
 * 不代表设备已收到并执行。
 */
let strategyReqSeq = 0
async function loadCurrentStrategy() {
  const seq = ++strategyReqSeq
  strategyMeta.value = null
  selected.value = undefined
  loadFailed.value = false
  loadingStrategy.value = true
  try {
    if (!deviceId.value) {
      current.value = undefined
      statusText.value = '未发布'
      return
    }
    const token = localStorage.getItem('ems_token')
    const res = await fetch(`/api/devices/${deviceId.value}/strategy`, {
      headers: token ? { Authorization: `Bearer ${token}` } : {}
    })
    if (seq !== strategyReqSeq) return // 设备已切走，丢弃旧响应
    if (!res.ok) {
      // 404 = 后端明确无策略记录，才算「未发布」；其余 HTTP 错误一律读取失败
      if (res.status === 404) {
        current.value = undefined
        statusText.value = '未发布'
      } else {
        loadFailed.value = true
        statusText.value = '读取失败'
      }
      return
    }
    const body = (await res.json()) as unknown
    if (seq !== strategyReqSeq) return
    // 兼容信封与裸响应两种风格
    const data: StrategyCurrent | null | undefined =
      body && typeof body === 'object' && 'code' in body
        ? (body as { data?: StrategyCurrent | null }).data
        : (body as StrategyCurrent | null)
    if (data && data.mode) {
      current.value = data.mode as StrategyMode
      strategyMeta.value = {
        modeName: data.modeName,
        versionNo: data.versionNo,
        status: data.status,
        canaryPct: data.canaryPct,
        updateTime: data.updateTime
      }
      statusText.value = '已发布'
    } else {
      current.value = undefined
      statusText.value = '未发布'
    }
  } catch {
    /* 网络异常：读取失败态（不伪装成未下发），状态归位不留上一设备脏显示 */
    if (seq === strategyReqSeq) {
      loadFailed.value = true
      statusText.value = '读取失败'
    }
  } finally {
    if (seq === strategyReqSeq) loadingStrategy.value = false
  }
}

watch(deviceId, () => void loadCurrentStrategy())

onMounted(() => {
  // 设备类型经 productId → 产品模板 category 关联（devices 行本身无 type 字段）
  loadingDevices.value = true
  Promise.all([
    listDevices(),
    listProducts().catch(() => [])
  ])
    .then(([devRes, products]) => {
      const rows = Array.isArray(devRes)
        ? devRes
        : ((devRes as { records?: { id: number; name: string; productId?: number }[] }).records ?? [])
      const pcsProductIds = new Set(
        (products as { id: number; category: string }[])
          .filter((p) => p.category === 'pcs')
          .map((p) => p.id)
      )
      pcsDevices.value = rows
        .filter((d) => d.productId != null && pcsProductIds.has(d.productId))
        .map((d) => ({ id: d.id, name: d.name }))
      if (pcsDevices.value.length) deviceId.value = pcsDevices.value[0].id
    })
    .catch(() => { /* 下拉空态，选卡时提示 */ })
    .finally(() => { loadingDevices.value = false })
})

const currentDeviceName = computed(
  () => pcsDevices.value.find((d) => d.id === deviceId.value)?.name ?? '未选择'
)

function pick(mode: StrategyMode) {
  if (!isAdmin.value) {
    ElMessage.warning('策略下发仅管理员可用')
    return
  }
  if (!deviceId.value) {
    ElMessage.warning('请先选择目标储能设备')
    return
  }
  // 已是当前生效策略：清空暂存选择，不产生确认条
  if (mode === current.value) {
    selected.value = undefined
    return
  }
  // 与当前生效一致：再次点击视为取消暂存选择
  selected.value = selected.value === mode ? undefined : mode
}

async function confirmDispatch() {
  const mode = selected.value
  if (!mode || !deviceId.value) return
  // 重入保护：下发期间确认条按钮已 loading，此处兜底快速双击（复审意见）
  if (dispatching.value) return
  // 钉住目标：await 期间设备下拉已禁用，仍以防御式快照防提示落错设备
  const targetDeviceId = deviceId.value
  const targetDeviceName = currentDeviceName.value
  dispatching.value = true
  statusText.value = '发布中...'
  try {
    await updateStrategy(targetDeviceId, mode)
    statusText.value = '已发布'
    ElMessage.success(`已向「${targetDeviceName}」发布「${MODES.find((m) => m.mode === mode)?.name}」配置，尚未确认设备执行`)
    selected.value = undefined
    // 重拉当前策略，刷新版本/时间/当前配置高亮（内部有竞态守卫，设备已切走时不会误写状态）
    await loadCurrentStrategy()
  } catch {
    statusText.value = '发布失败'
  } finally {
    dispatching.value = false
  }
}
</script>

<style scoped>
.strategy-panel {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 20px;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.panel-title-wrap {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.panel-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  letter-spacing: -0.01em;
}
.panel-sub {
  font-size: 12px;
  color: var(--text-muted);
}
.mode-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin-top: 16px;
}
.mode-card {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px;
  text-align: left;
  background: var(--bg-sunken);
  border: 1px solid var(--border-base);
  border-radius: 12px;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
}
.mode-card:hover:not(.disabled) {
  transform: translateY(-2px);
  box-shadow: var(--card-shadow-hover);
  border-color: var(--border-strong);
}
.mode-card.active {
  background: color-mix(in srgb, var(--brand-600) 7%, var(--bg-card));
  border-color: color-mix(in srgb, var(--brand-600) 45%, transparent);
}
.mode-card.selected {
  border-color: var(--brand-600);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--brand-600) 15%, transparent);
}
.mode-card.disabled {
  cursor: not-allowed;
  opacity: 0.72;
}
.mode-icon {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: color-mix(in srgb, var(--text-muted) 12%, transparent);
  color: var(--text-secondary);
  flex-shrink: 0;
  transition: all 0.18s ease;
}
.mode-icon.active {
  background: color-mix(in srgb, var(--brand-600) 13%, transparent);
  color: var(--brand-600);
}
.mode-text {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.mode-name {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  line-height: 1.3;
}
.mode-badge {
  font-size: 10px;
  font-weight: 500;
  color: var(--brand-600);
  background: color-mix(in srgb, var(--brand-600) 12%, transparent);
  border-radius: 999px;
  padding: 0 7px;
  line-height: 17px;
}
.mode-desc {
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.4;
}
.mode-check {
  position: absolute;
  top: 10px;
  right: 10px;
  color: var(--brand-600);
}
/* 两步确认条：淡入上滑 */
.confirm-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
  padding: 10px 14px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--brand-600) 8%, transparent);
  border: 1px solid color-mix(in srgb, var(--brand-600) 30%, transparent);
}
.confirm-text {
  font-size: 13px;
  color: var(--text-primary);
}
.confirm-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.confirm-bar-enter-active {
  transition: all 0.22s cubic-bezier(0.25, 0.8, 0.25, 1);
}
.confirm-bar-leave-active {
  transition: all 0.15s ease;
}
.confirm-bar-enter-from,
.confirm-bar-leave-to {
  opacity: 0;
  transform: translateY(6px);
}
.meta-grid {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 8px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--border-base);
}
.meta-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.meta-item .k {
  font-size: 12px;
  color: var(--text-muted);
}
.meta-item .v {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-primary);
  display: flex;
  align-items: center;
  gap: 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.load-failed {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
  padding: 10px 14px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--danger-500) 8%, transparent);
  border: 1px solid color-mix(in srgb, var(--danger-500) 30%, transparent);
  font-size: 13px;
  color: var(--danger-text);
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}
.status-dot.success {
  background: var(--success-500);
}
.status-dot.danger {
  background: var(--danger-500);
}
.status-dot.idle {
  background: var(--text-muted);
}
@media (max-width: 1400px) {
  .mode-grid {
    grid-template-columns: repeat(2, 1fr);
  }
  .meta-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}
</style>
