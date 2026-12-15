<template>
  <view class="detail">
    <!-- 设备档案 -->
    <view class="card">
      <view class="flex-between">
        <text class="device-name">{{ device?.name || '设备详情' }}</text>
        <view v-if="device" class="chip" :class="device?.status === 'online' ? 'success' : 'info'">
          <view class="chip-dot" />
          <text>{{ device?.status === 'online' ? '在线' : '离线' }}</text>
        </view>
      </view>
      <view v-if="device" class="flex-row meta">
        <text class="text-muted">SN {{ device.sn }}</text>
        <text class="text-muted">心跳 {{ fmtTime(device.lastHeartbeat) || '-' }}</text>
      </view>
      <view v-if="device" class="site-row" @tap="goSite">
        <text class="text-secondary">所属站点 · {{ siteName }}</text>
        <text class="text-link">查看账单 ›</text>
      </view>
      <view v-if="error" class="error-text">{{ error }}</view>
    </view>

    <!-- 设备影子：后端物模型属性名不固定，逐项罗列 -->
    <view class="card">
      <view class="card-title">
        <text>实时状态</text>
        <text class="text-muted">刷新于 {{ updateTime || '-' }}</text>
      </view>
      <view v-if="!entries.length" class="empty-text" :class="stateError ? 'error-text' : 'text-muted'">
        {{ stateLoading ? '加载中...' : (stateError || '暂无实时数据（设备未上报或离线）') }}
      </view>
      <view v-for="e in entries" :key="e.key" class="state-row">
        <text class="text-secondary">{{ e.label }}</text>
        <text class="state-value">{{ e.value }}</text>
      </view>
    </view>

    <!-- 遥测曲线：与 Web 设备详情同源接口，按指标分桶展示近 6 小时均值 -->
    <view class="card">
      <view class="card-title">
        <text>遥测曲线</text>
        <text class="text-muted">近 6 小时 · 均值</text>
      </view>
      <view v-if="telemetryLoading" class="empty-text text-muted">加载中...</view>
      <view v-else-if="telemetryError" class="error-text">{{ telemetryError }}，下拉重试</view>
      <view v-else-if="!telemetrySeries.length" class="empty-text text-muted">暂无遥测数据（设备未上报）</view>
      <view v-for="s in telemetrySeries" :key="s.metric" class="metric-block">
        <view class="metric-head">
          <text class="text-secondary">{{ s.label }}</text>
          <text class="state-value">{{ s.latest }}</text>
        </view>
        <view class="spark">
          <view v-for="(p, i) in s.points" :key="i" class="spark-bar" :style="{ width: p.width + '%' }" />
        </view>
        <view class="flex-between text-muted spark-axis">
          <text>{{ s.firstTime }}</text>
          <text>{{ s.lastTime }}</text>
        </view>
      </view>
    </view>

    <!-- 储能 PCS：站点运行模式切换（后端无直接充放电指令，统一走策略版本） -->
    <view v-if="isPcs" class="card">
      <view class="card-title"><text>运行模式</text></view>
      <StrategySwitch :device-id="deviceId" :device-name="device?.name || ''" />
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app'
import {
  getDevice,
  getDeviceState,
  getDeviceTelemetry,
  getProducts,
  type DeviceItem,
  type DeviceTelemetryHistory,
  type ProductItem
} from '@/api/device'
import { getSites, type SiteItem } from '@/api/revenue'
import { fmtTime } from '@/utils/format'
import StrategySwitch from '@/components/StrategySwitch.vue'

const deviceId = ref(0)
const device = ref<DeviceItem | null>(null)
const products = ref<ProductItem[]>([])
const state = ref<Record<string, unknown>>({})
const stateLoading = ref(false)
const updateTime = ref('')
const error = ref('')
/** 实时状态拉取失败的独立语义（≠设备离线空态） */
const stateError = ref('')
const sites = ref<SiteItem[]>([])
const telemetry = ref<DeviceTelemetryHistory | null>(null)
const telemetryLoading = ref(false)
const telemetryError = ref('')

const METRIC_LABELS: Record<string, string> = {
  soc: '储能 SOC (%)',
  activePower: '有功功率 (kW)',
  loadPower: '负荷功率 (kW)',
  pvPower: '光伏功率 (kW)',
  gridPower: '并网功率 (kW)',
  voltage: '电压 (V)',
  current: '电流 (A)',
  temperature: '温度 (℃)',
  todayChargeKwh: '今日充电量 (kWh)'
}

function metricLabel(metric: string): string {
  return METRIC_LABELS[metric] || metric
}

const siteName = computed(() => {
  const id = device.value?.siteId
  return sites.value.find((s) => s.id === id)?.name || (id ? `站点 #${id}` : '未绑定站点')
})

const isPcs = computed(() =>
  products.value.some((p) => p.id === device.value?.productId && p.category === 'pcs')
)

const entries = computed(() =>
  Object.entries(state.value).map(([key, value]) => ({
    key,
    label: metricLabel(key),
    value: typeof value === 'object' ? JSON.stringify(value) : String(value ?? '-')
  }))
)

/** 柱状条宽按当前序列最大值归一，保留最小可见宽度；只展示最近 10 个分桶 */
const telemetrySeries = computed(() =>
  (telemetry.value?.series || []).slice(0, 3).map((s) => {
    const points = s.points.slice(-10).map((p) => ({ time: p.time, value: Number(p.avg) }))
    const max = Math.max(...points.map((p) => (Number.isFinite(p.value) ? p.value : 0)), 1)
    return {
      metric: s.metric,
      label: metricLabel(s.metric),
      latest: points.length ? points[points.length - 1].value.toFixed(1) : '-',
      firstTime: points[0]?.time || '',
      lastTime: points[points.length - 1]?.time || '',
      points: points.map((p) => ({
        time: p.time,
        width: Math.max(4, Math.round((Number.isFinite(p.value) ? p.value : 0) / max * 100))
      }))
    }
  }).filter((s) => s.points.length)
)

function goSite() {
  uni.switchTab({ url: '/pages/revenue/report' })
}

async function load() {
  error.value = ''
  // M2-08：无效 id（路由参数缺失/NaN→0）直接报参数错误，不落入“设备未上报或离线”的误导空态
  if (!deviceId.value) {
    stateError.value = '参数错误：设备 ID 无效'
    return
  }
  stateError.value = ''
  telemetryError.value = ''
  try {
    device.value = await getDevice(deviceId.value)
    // 产品接口需 storage/evcs 模块权限，未开通模块的租户会 403：降级为空数组按空处理
    // （isPcs=false 仅隐藏"运行模式"卡片），设备档案本身不受影响、也不误报整页错误
    products.value = await getProducts().catch(() => [])
    sites.value = await getSites().then((r) => r.records || []).catch(() => [])
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  }
  stateLoading.value = true
  try {
    state.value = await getDeviceState(deviceId.value)
    updateTime.value = new Date().toLocaleTimeString('zh-CN')
  } catch {
    // M2-08：拉取失败 ≠ 设备未上报/离线（可能只是网络异常），区分语义避免误导排查方向
    stateError.value = '实时状态加载失败，可能为网络异常，下拉重试'
    state.value = {}
  } finally {
    stateLoading.value = false
  }
  telemetryLoading.value = true
  try {
    telemetry.value = await getDeviceTelemetry(deviceId.value, 6)
  } catch {
    telemetry.value = null
    telemetryError.value = '遥测历史加载失败'
  } finally {
    telemetryLoading.value = false
  }
}

onLoad((options) => {
  deviceId.value = Number(options?.id || 0)
})

onMounted(() => {
  load()
})

// M2-08：失败文案引导“下拉重试”，页面须真正支持下拉刷新（pages.json 已开启）
onPullDownRefresh(async () => {
  try {
    await load()
  } finally {
    uni.stopPullDownRefresh()
  }
})
</script>

<style scoped>
.meta {
  margin-top: 14rpx;
  justify-content: space-between;
}

.device-name {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--text-1);
}

.site-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 14rpx;
  padding-top: 14rpx;
  border-top: 1rpx solid var(--hairline);
  font-size: 24rpx;
}

.text-link {
  color: var(--brand);
}

.metric-block {
  padding: 16rpx 0;
  border-bottom: 1rpx solid var(--hairline);
}

.metric-block:last-child {
  border-bottom: none;
}

.metric-head,
.spark-axis {
  font-size: 24rpx;
}

.spark {
  display: flex;
  align-items: flex-end;
  height: 64rpx;
  margin: 10rpx 0 6rpx;
  gap: 4rpx;
}

.spark-bar {
  height: 100%;
  background: var(--brand);
  opacity: 0.65;
  border-radius: 4rpx 4rpx 0 0;
}

.state-row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  padding: 18rpx 0;
  border-bottom: 1rpx solid var(--hairline);
  font-size: 26rpx;
}

.state-row:last-child {
  border-bottom: none;
}

.state-value {
  font-weight: 600;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
</style>
