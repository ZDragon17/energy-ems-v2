<template>
  <view class="home">
    <!-- 顶部问候（天气无数据源，已移除） -->
    <view class="header">
      <view>
        <text class="hello">您好，{{ nickname }}</text>
        <text class="date">{{ today }}</text>
      </view>
    </view>

    <view v-if="ovError" class="card error-text">概览加载失败：{{ ovError }}</view>

    <!-- 4 个数据卡片：口径见 api/home.ts；Stale 表示非今日数据 -->
    <view v-else class="grid">
      <view v-for="m in kpiCards" :key="m.label" class="grid-item card" @tap="goKpi(m.label)">
        <view class="kpi-top">
          <text class="grid-label">{{ m.label }}</text>
          <view class="kpi-icon" :class="m.tone">
            <uni-icons :type="m.icon" size="16" :color="iconColor(m.tone)" />
          </view>
        </view>
        <view class="grid-value-row">
          <text class="grid-value">{{ m.value }}</text>
          <text v-if="m.unit" class="unit">{{ m.unit }}</text>
        </view>
        <text v-if="m.extra" class="kpi-extra" :class="m.extraTone">{{ m.extra }}</text>
      </view>
    </view>

    <!-- 光伏逐时功率柱状图（纯 div），取后端最近完整数据日 -->
    <view class="card">
      <view class="card-title">
        <text>光伏功率曲线</text>
        <text class="text-muted">{{ curve?.dataDate || '' }}{{ curve?.stale ? '（历史）' : '' }} · kW</text>
      </view>
      <view v-if="curveError" class="error-text">{{ curveError }}</view>
      <view v-else-if="!pvPoints.length" class="text-muted empty-text">{{ loading ? '加载中...' : '暂无功率数据' }}</view>
      <view v-else class="chart">
        <view
          v-for="(item, idx) in pvPoints"
          :key="item.hour"
          class="bar-col"
          @tap="onBarTap(item)"
        >
          <view class="bar-wrap">
            <view class="bar" :style="{ height: barHeight(item.value) + 'rpx' }"></view>
          </view>
          <!-- 24 根柱子标签过密，每 4 小时标一次 -->
          <text class="bar-label">{{ idx % 4 === 0 ? item.hour.slice(0, 2) : '' }}</text>
        </view>
      </view>
    </view>

    <!-- 站点运行模式切换（替代原"一键充放电"：后端无直接充放电接口） -->
    <view class="card">
      <view class="card-title"><text>站点运行模式</text></view>
      <view v-if="pcsError" class="error-text">{{ pcsError }}</view>
      <view v-else-if="!pcsDevices.length" class="text-muted empty-text">{{ loading ? '加载中...' : '暂无储能 PCS 设备' }}</view>
      <template v-else>
        <picker :range="pcsDevices" range-key="label" :value="pcsIndex" @change="onPcsChange">
          <view class="picker-row">
            <text class="picker-label">目标站点设备</text>
            <view class="flex-row">
              <text class="picker-value">{{ pcsDevices[pcsIndex].label }}</text>
              <uni-icons type="right" size="14" color="#8e8e93" />
            </view>
          </view>
        </picker>
        <StrategySwitch :device-id="pcsDevices[pcsIndex].id" :device-name="pcsDevices[pcsIndex].name" />
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { onPullDownRefresh } from '@dcloudio/uni-app'
import { getHomeOverview, getPowerCurve, type HomeOverview, type PowerCurve } from '@/api/home'
import { getDeviceList, getProducts } from '@/api/device'
import { getSites } from '@/api/revenue'
import { errMsg } from '@/api/request'
import { BRAND, SUCCESS, WARNING, DANGER, INFO } from '@/utils/theme'
import { fmtNum } from '@/utils/format'
import StrategySwitch from '@/components/StrategySwitch.vue'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const nickname = computed(() => userStore.userInfo.nickname || '用户')
const today = new Date().toLocaleDateString('zh-CN', {
  year: 'numeric',
  month: 'long',
  day: 'numeric',
  weekday: 'long'
})

/** KPI → 下一步：收益去报表，设备/SOC 去设备列表，告警去告警中心 */
function goKpi(label: string) {
  const url = label === '今日收益' || label === '今日充电量'
    ? '/pages/revenue/report'
    : label === '告警中心'
      ? '/pages/alert/list'
      : '/pages/device/list'
  uni.switchTab({ url })
}

const loading = ref(false)
const overview = ref<HomeOverview>({})
const ovError = ref('')
const curve = ref<PowerCurve | null>(null)
const curveError = ref('')

interface PcsOption { id: number; name: string; label: string }
const pcsDevices = ref<PcsOption[]>([])
const pcsIndex = ref(0)
const pcsError = ref('')

const pvPoints = computed(() => {
  const c = curve.value
  if (!c || !c.hours?.length) return []
  return c.hours.map((hour, i) => ({ hour, value: c.pv?.[i] ?? 0 }))
})

const maxValue = computed(() => pvPoints.value.reduce((m, i) => Math.max(m, i.value), 0) || 1)

function barHeight(value: number): number {
  // 最高 240rpx；负值（理论上光伏不会出现）按 0 处理
  return Math.round((Math.max(value, 0) / maxValue.value) * 240)
}

/** 点柱看数：移动端比 hover 可行的读数方式 */
function onBarTap(item: { hour: string; value: number }) {
  uni.showToast({ title: `${item.hour} · ${fmtNum(item.value, 1)} kW`, icon: 'none' })
}

/** 今日收益/充电量口径为最近账单日（R79）：dataDate 非今日时副标注提示，与 Web 端 dashboard dateExtra 同语义 */
function billDateNote(dataDate?: string): string {
  if (!dataDate) return ''
  const now = new Date()
  const today = [
    now.getFullYear(),
    String(now.getMonth() + 1).padStart(2, '0'),
    String(now.getDate()).padStart(2, '0')
  ].join('-')
  return dataDate !== today ? `截至 ${dataDate}` : ''
}

/** KPI 卡：数值深色主体，语义只上图标（与 Web StatCard 同语言，不再整卡染绿）；extraTone 区分副标注配色（gray=数据口径提示 / warning=读数过期） */
const kpiCards = computed(() => {
  const note = billDateNote(overview.value.dataDate)
  return [
    {
      label: '今日收益',
      value: `¥${fmtNum(overview.value.todayRevenue)}`,
      unit: '',
      icon: 'wallet',
      tone: 'success',
      extra: note,
      extraTone: 'gray'
    },
    {
      label: '储能 SOC',
      value: fmtNum(overview.value.soc, 0),
      unit: '%',
      icon: 'loop',
      tone: 'brand',
      extra: overview.value.socStale ? '读数非实时' : '',
      extraTone: 'warning'
    },
    {
      label: '变压器负荷率',
      value: fmtNum(overview.value.transformerLoadPct, 1),
      unit: '%',
      icon: 'bars',
      tone: 'warning',
      extra: overview.value.transformerStale ? '读数非实时' : '',
      extraTone: 'warning'
    },
    {
      label: '今日充电量',
      value: fmtNum(overview.value.todayChargeKwh),
      unit: 'kWh',
      icon: 'download-filled',
      tone: 'brand',
      extra: note,
      extraTone: 'gray'
    }
  ]
})

/** uni-icons 颜色取语义色（从 theme.ts 取，与 App.vue token 同源） */
function iconColor(tone: string): string {
  const map: Record<string, string> = {
    success: SUCCESS,
    warning: WARNING,
    danger: DANGER,
    brand: BRAND
  }
  return map[tone] || BRAND
}

/** 储能 PCS 设备 = 产品模板 category 为 pcs 的设备（设备行本身无类型字段），与 Web 策略面板一致 */
async function loadPcsDevices() {
  pcsError.value = ''
  try {
    const [devices, products, sites] = await Promise.all([
      getDeviceList(),
      getProducts().catch(() => []), // 复审 P2-G：模块裁剪租户 products 403 不拖垮策略面板（同 device/list.vue 口径）
      getSites().catch(() => null) // 站点名仅用于展示，失败不影响下发
    ])
    const pcsIds = new Set(products.filter((p) => p.category === 'pcs').map((p) => p.id))
    const siteName = new Map((sites?.records || []).map((s) => [s.id, s.name]))
    pcsDevices.value = devices
      .filter((d) => d.productId != null && pcsIds.has(d.productId))
      .map((d) => ({ id: d.id, name: d.name, label: `${siteName.get(d.siteId) || '站点' + d.siteId} / ${d.name}` }))
    if (pcsIndex.value >= pcsDevices.value.length) pcsIndex.value = 0
  } catch (e) {
    pcsError.value = errMsg(e)
  }
}

function onPcsChange(e: { detail: { value: number | string } }) {
  pcsIndex.value = Number(e.detail.value)
}

async function loadData() {
  loading.value = true
  // 各卡片独立加载，单个接口失败只影响对应卡片
  await Promise.all([
    getHomeOverview()
      .then((ov) => { overview.value = ov || {}; ovError.value = '' })
      .catch((e) => { ovError.value = errMsg(e) }),
    getPowerCurve()
      .then((c) => { curve.value = c; curveError.value = '' })
      .catch((e) => { curveError.value = errMsg(e) }),
    loadPcsDevices()
  ])
  loading.value = false
}

onMounted(() => {
  loadData()
})

// 页面级下拉刷新（pages.json 已开启 enablePullDownRefresh）
onPullDownRefresh(async () => {
  await loadData()
  uni.stopPullDownRefresh()
})
</script>

<style scoped>
.home {
  padding-bottom: 48rpx;
}

.header {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  padding: 40rpx 36rpx 12rpx;
}

.hello {
  display: block;
  font-size: 40rpx;
  font-weight: 700;
  color: var(--text-1);
  letter-spacing: -0.01em;
}

.date {
  display: block;
  font-size: 24rpx;
  color: var(--text-3);
  margin-top: 8rpx;
}

/* ---- KPI 2×2 网格（grid 保证两列，不受 box-sizing 影响） ---- */
.grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 20rpx;
  padding: 0 24rpx;
  margin-bottom: 20rpx;
}

.grid-item {
  margin: 0;
  display: flex;
  flex-direction: column;
  box-sizing: border-box;
}

.kpi-top {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
}

.grid-label {
  font-size: 24rpx;
  color: var(--text-2);
  flex: 1;
  margin-right: 8rpx;
}

/* 图标小色块：同色淡底（与 Web StatCard 同款） */
.kpi-icon {
  width: 48rpx;
  height: 48rpx;
  border-radius: 14rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.kpi-icon.brand {
  background: var(--brand-tint);
}
.kpi-icon.success {
  background: rgba(48, 177, 92, 0.12);
}
.kpi-icon.warning {
  background: rgba(245, 158, 11, 0.14);
}
.kpi-icon.danger {
  background: rgba(255, 59, 48, 0.1);
}

.grid-value-row {
  display: flex;
  flex-direction: row;
  align-items: baseline;
  margin-top: 16rpx;
}

.grid-value {
  font-size: 44rpx;
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.01em;
}

.unit {
  font-size: 22rpx;
  color: var(--text-3);
  margin-left: 6rpx;
  font-weight: 500;
}

.kpi-extra {
  font-size: 20rpx;
  color: var(--warning-text);
  margin-top: 8rpx;
}

/* 数据口径副标注（截至账单日）用中性灰，区别于读数过期的警示色 */
.kpi-extra.gray {
  color: var(--text-3);
}

/* ---- 光伏柱状图 ---- */
.chart {
  display: flex;
  flex-direction: row;
  align-items: flex-end;
  justify-content: space-between;
  height: 320rpx;
}

.bar-col {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.bar-wrap {
  height: 240rpx;
  display: flex;
  align-items: flex-end;
  justify-content: center;
}

.bar {
  width: 18rpx;
  background: linear-gradient(180deg, #4d9fff, var(--brand));
  border-radius: 10rpx 10rpx 0 0;
  min-height: 4rpx;
}

.bar-label {
  font-size: 20rpx;
  color: var(--text-3);
  margin-top: 10rpx;
  font-variant-numeric: tabular-nums;
}

/* ---- 设备选择行 ---- */
.picker-row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  background: var(--bg-page);
  border-radius: 16rpx;
  padding: 20rpx 24rpx;
  margin-bottom: 20rpx;
}

.picker-label {
  font-size: 26rpx;
  color: var(--text-2);
  white-space: nowrap;
  margin-right: 16rpx;
}

.picker-value {
  flex: 1;
  text-align: right;
  font-size: 26rpx;
  color: var(--text-1);
  font-weight: 500;
  margin-right: 8rpx;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
</style>
