<template>
  <PageContainer>
    <template #title>充电桩监控</template>
    <template #description>各充电桩实时状态 · 数据每 30 秒自动刷新</template>

    <!-- 汇总条：总量/状态分布/实时总功率。仅在拿到真实数据后渲染，
         加载中/失败时隐藏，不显示编造的 0（Opus 终审 P2） -->
    <div v-if="!error && chargers.length" class="summary-bar card">
      <div class="sum-item">
        <span class="sum-value num">{{ chargers.length }}</span>
        <span class="sum-label">充电桩总数</span>
      </div>
      <div class="sum-divider" />
      <div v-for="s in statusSummary" :key="s.key" class="sum-item">
        <span class="sum-value num" :class="s.key">{{ s.count }}</span>
        <span class="sum-label">{{ s.label }}</span>
      </div>
      <div class="sum-divider" />
      <div class="sum-item">
        <span class="sum-value num">{{ totalPowerKw == null ? '--' : fmtNum(totalPowerKw) }}</span>
        <span class="sum-label">{{ totalPowerLabel }}</span>
      </div>
    </div>

    <div v-if="error" class="state-block card">
      <el-empty :image-size="80" :description="error">
        <el-button type="primary" @click="reload">重试</el-button>
      </el-empty>
    </div>
    <el-empty v-else-if="!loading && !chargers.length" description="暂无充电桩数据" :image-size="80" />
    <el-row v-else v-loading="loading" :gutter="16" class="grid">
      <el-col v-for="c in chargers" :key="c.id" :span="6" class="grid-col">
        <div class="charger-card card" :class="c.status">
          <div class="head">
            <span class="name-wrap">
              <span class="dot" :class="c.status" />
              <span class="name">{{ c.name }}</span>
            </span>
            <StatusTag :value="c.status" />
          </div>
          <div class="power">
            <span class="power-num num">{{ c.powerKw == null ? '--' : fmtNum(c.powerKw) }}</span>
            <span class="power-unit">kW</span>
            <span class="power-label">当前功率</span>
          </div>
          <div class="foot">
            <span class="foot-item">
              {{ c.kwhDate ? c.kwhDate.slice(5) + ' 充电量' : '数据日充电量' }}
              <b class="num">{{ c.todayKwh == null ? '--' : fmtNum(c.todayKwh) }}</b> kWh
            </span>
            <span class="foot-item muted">
              {{ reportAgeText(c.lastReportMinAgo) }}
            </span>
          </div>
        </div>
      </el-col>
    </el-row>

    <!-- 充电会话：一次充电的全生命周期（参考 orise 充电订单建模），遥测驱动状态机 -->
    <el-card shadow="never" style="margin-top: 16px">
      <template #header>
        <div style="display: flex; align-items: center; gap: 10px">
          <span style="font-weight: 600">充电会话</span>
          <span style="color: var(--text-muted); font-size: 12px">充电开始→结束的完整记录，电量与费用自动结算</span>
          <el-radio-group v-model="sessionFilter" size="small" style="margin-left: auto" @change="loadSessions">
            <el-radio-button value="">全部</el-radio-button>
            <el-radio-button value="charging">充电中</el-radio-button>
            <el-radio-button value="finished">已结束</el-radio-button>
          </el-radio-group>
        </div>
      </template>
      <el-table :data="sessions" size="small" v-loading="sessionsLoading" empty-text="暂无充电会话">
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'charging' ? 'success' : 'info'" size="small" disable-transitions>
              {{ row.status === 'charging' ? '充电中' : '已结束' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="deviceSn" label="桩 SN" width="130" show-overflow-tooltip />
        <el-table-column label="开始" width="150">
          <template #default="{ row }">{{ fmtTime(row.startTime) }}</template>
        </el-table-column>
        <el-table-column label="结束" width="150">
          <template #default="{ row }">{{ row.endTime ? fmtTime(row.endTime) : '--' }}</template>
        </el-table-column>
        <el-table-column label="电量(kWh)" width="100" align="right">
          <template #default="{ row }">{{ row.energyKwh == null ? '--' : fmtNum(row.energyKwh) }}</template>
        </el-table-column>
        <el-table-column label="电费(元)" width="100" align="right">
          <template #default="{ row }">{{ row.elecFee == null ? '--' : fmtNum(row.elecFee) }}</template>
        </el-table-column>
        <el-table-column label="服务费(元)" width="100" align="right">
          <template #default="{ row }">{{ row.serviceFee == null ? '--' : fmtNum(row.serviceFee) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="100" align="right">
          <template #default="{ row }">{{ row.totalFee == null ? '--' : fmtNum(row.totalFee) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onActivated, onDeactivated, onUnmounted, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import { usePolling } from '@/composables/usePageData'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum, fmtTime } from '@/utils/format'
import request from '@/api/request'
import { listChargeSessions, type ChargeSession } from '@/api/evcs'
import { subscribeRealtime } from '@/api/realtime'

/** 充电会话列表（进行中在前）：随轮询一起刷新，与桩卡片同一数据源节奏 */
const sessions = ref<ChargeSession[]>([])
const sessionsLoading = ref(false)
const sessionFilter = ref('')

async function loadSessions() {
  sessionsLoading.value = true
  try {
    const r = await listChargeSessions({
      status: sessionFilter.value || undefined,
      page: 1,
      size: 20
    })
    // 后端排序：charging 在前、finished 按 start 倒序，前端按状态过滤后保持
    sessions.value = r.records ?? []
  } finally {
    sessionsLoading.value = false
  }
}

/**
 * 后端 /dashboard/chargers 契约：status 为 charging/idle/offline，
 * todayKwh（最近数据日累计充电量）与 lastReportMinAgo（最后上报分钟数）为增量字段，
 * 旧响应缺失时对应展示 --，不编造数值。
 */
type ChargerStatus = 'charging' | 'idle' | 'offline' | 'fault'

interface Charger {
  id: number
  name: string
  status: ChargerStatus
  powerKw: number | null
  todayKwh?: number | null
  /** 充电量所属数据日（YYYY-MM-DD，增量字段；旧响应缺省不显示日期） */
  kwhDate?: string
  /** undefined=旧后端缺字段；null=无功率读数；数字=距最后上报分钟数 */
  lastReportMinAgo?: number | null
}

const chargers = ref<Charger[]>([])
const loading = ref(false)
const error = ref('')

async function reload() {
  loading.value = true
  error.value = ''
  try {
    const list = await request.get<unknown, Charger[]>('/dashboard/chargers')
    chargers.value = (Array.isArray(list) ? list : []).map((d, i) => ({
      id: d.id ?? i + 1,
      // 名称缺失显示 --，不编造编号
      name: d.name ?? '--',
      status: (d.status as ChargerStatus) ?? 'idle',
      powerKw: d.powerKw ?? null,
      todayKwh: d.todayKwh ?? null,
      kwhDate: typeof d.kwhDate === 'string' ? d.kwhDate : undefined,
      // 区分「旧后端缺字段(→undefined，显示 --)」与「后端明确 null=从未上报」
      lastReportMinAgo: 'lastReportMinAgo' in d ? ((d.lastReportMinAgo as number | null) ?? null) : undefined
    }))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

void reload()
// BasicLayout 用 keep-alive 缓存页面，切走不触发 onUnmounted；usePolling 在 deactivated/页面隐藏时暂停
usePolling(reload, 30_000)
// 会话列表与桩卡片同节奏刷新（30s），页面激活时拉一次
void loadSessions()
usePolling(loadSessions, 30_000)
// keep-alive 活跃标志：切走（deactivated）后 SSE 推送不再触发重拉（否则同窗口其他菜单下
// Network 持续每秒一次 /dashboard/chargers——请求泄漏，与轮询的 deactivated 暂停同口径）
let pageActive = true
onActivated(() => {
  pageActive = true
})
onDeactivated(() => {
  pageActive = false
})
// SSE 实时刷新信号（遥测冲刷 ≥1s 一次）：推到即重拉；页面隐藏/keep-alive 切走时跳过，轮询兜底
const offRealtime = subscribeRealtime((event) => {
  if (event === 'telemetry.tick' && !document.hidden && pageActive) void reload()
})
onUnmounted(() => offRealtime())

const statusSummary = computed(() => {
  const count = (k: ChargerStatus) => chargers.value.filter((c) => c.status === k).length
  const items: Array<{ key: ChargerStatus; label: string; count: number }> = [
    { key: 'charging' as const, label: '充电中', count: count('charging') },
    { key: 'idle' as const, label: '空闲', count: count('idle') },
    { key: 'offline' as const, label: '离线', count: count('offline') }
  ]
  // 后端状态机只产出 charging/idle/offline，无故障检测；
  // 显示"故障 0"等于声称已检测且无故障，待后端支持 fault 后再展示（Opus 终审）
  if (chargers.value.some((c) => c.status === 'fault')) {
    items.push({ key: 'fault' as const, label: '故障', count: count('fault') })
  }
  return items
})

const withReadingCount = computed(() => chargers.value.filter((c) => c.powerKw != null).length)

/**
 * 实时总功率：只累加有读数的桩；全部无读数（离线）返回 null 展示 "--"，
 * 不把 null 当 0 求和伪装成真实零功率（复审意见）。
 */
const totalPowerKw = computed<number | null>(() => {
  if (!withReadingCount.value) return null
  return chargers.value.reduce((s, c) => s + (c.powerKw ?? 0), 0)
})

const totalPowerLabel = computed(() =>
  totalPowerKw.value == null
    ? '实时总功率 kW'
    : `实时总功率 kW · ${withReadingCount.value}/${chargers.value.length} 桩有读数`
)

/**
 * 上报新鲜度文案：与后端 FRESH_WINDOW(2h) 口径一致，>60 分钟按小时计。
 * 该字段统计的是 chargingPower 读数（与状态机同源），null 措辞为「无功率读数」。
 * undefined=旧后端无此字段（显示 -- 不编造）。
 */
function reportAgeText(minAgo: number | null | undefined): string {
  if (minAgo === undefined) return '--'
  if (minAgo == null) return '无功率读数'
  if (minAgo < 1) return '刚刚上报'
  if (minAgo < 60) return `${minAgo} 分钟前上报`
  return `${Math.round(minAgo / 60)} 小时前上报`
}
</script>

<style scoped>
/* 汇总条：横向分段，数值用等宽数字 */
.summary-bar {
  display: flex;
  align-items: center;
  gap: 28px;
  padding: 14px 24px;
  margin-bottom: 16px;
  overflow-x: auto;
}
.sum-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex-shrink: 0;
}
.sum-value {
  font-size: 20px;
  font-weight: 650;
  line-height: 1.2;
  color: var(--text-primary);
}
.sum-value.charging {
  color: var(--success-text);
}
.sum-value.idle {
  color: var(--info-text);
}
.sum-value.offline {
  color: var(--text-muted);
}
.sum-value.fault {
  color: var(--danger-text);
}
.sum-label {
  font-size: 12px;
  color: var(--text-muted);
}
.sum-divider {
  width: 1px;
  height: 28px;
  background: var(--border-base);
  flex-shrink: 0;
}
.grid-col {
  margin-bottom: 16px;
}
/* 状态卡：左侧色条 + 悬浮上浮，充电中带呼吸光晕 */
.charger-card {
  position: relative;
  padding: 16px 18px 14px 22px;
  overflow: hidden;
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}
.charger-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--card-shadow-hover);
}
.charger-card::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
  background: var(--border-base);
}
.charger-card.charging::before {
  background: var(--success-500);
}
.charger-card.idle::before {
  background: var(--info-500);
}
.charger-card.fault::before {
  background: var(--danger-500);
}
.charger-card.offline::before {
  background: var(--border-strong);
}
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}
.name-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.name {
  font-weight: 600;
  font-size: 14px;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--border-strong);
}
.dot.idle {
  background: var(--info-500);
}
.dot.charging {
  background: var(--success-500);
  animation: pulse 1.6s ease-in-out infinite;
}
.dot.fault {
  background: var(--danger-500);
  animation: pulse 0.8s ease-in-out infinite;
}
.power {
  display: flex;
  align-items: baseline;
  gap: 5px;
}
.power-num {
  font-size: 26px;
  font-weight: 650;
  line-height: 1.1;
  color: var(--text-primary);
}
.power-unit {
  font-size: 12px;
  color: var(--text-muted);
  font-weight: 500;
}
.power-label {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-muted);
}
.foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border-base);
  font-size: 12px;
  color: var(--text-secondary);
}
.foot-item b {
  font-weight: 600;
  color: var(--text-primary);
}
.foot-item.muted {
  color: var(--text-muted);
}
@keyframes pulse {
  50% {
    opacity: 0.35;
  }
}
.state-block {
  padding: 32px;
}
/* 窄屏：汇总条换行铺开，避免「实时总功率」等关键指标默认落在视口外且无横滑提示（R174） */
@media (max-width: 640px) {
  .summary-bar {
    flex-wrap: wrap;
    gap: 12px 20px;
    padding: 12px 16px;
  }
  .sum-divider {
    display: none;
  }
}
</style>
