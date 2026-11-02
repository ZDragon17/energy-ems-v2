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
      <view class="grid-item card">
        <text class="grid-label">今日收益</text>
        <text class="grid-value">¥{{ fmtNum(overview.todayRevenue) }}</text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">储能 SOC{{ overview.socStale ? '（非实时）' : '' }}</text>
        <text class="grid-value">{{ fmtNum(overview.soc, 0) }}<text class="unit">%</text></text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">变压器负荷率{{ overview.transformerStale ? '（非实时）' : '' }}</text>
        <text class="grid-value">{{ fmtNum(overview.transformerLoadPct, 1) }}<text class="unit">%</text></text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">今日充电量</text>
        <text class="grid-value">{{ fmtNum(overview.todayChargeKwh) }}<text class="unit">kWh</text></text>
      </view>
    </view>

    <!-- 光伏逐时功率柱状图（纯 div），取后端最近完整数据日 -->
    <view class="card">
      <view class="card-title">
        <text>光伏功率曲线</text>
        <text class="text-muted">{{ curve?.dataDate || '' }}{{ curve?.stale ? '（历史）' : '' }} 单位：kW</text>
      </view>
      <view v-if="curveError" class="error-text">{{ curveError }}</view>
      <view v-else-if="!pvPoints.length" class="text-muted empty-text">{{ loading ? '加载中...' : '暂无功率数据' }}</view>
      <view v-else class="chart">
        <view
          v-for="(item, idx) in pvPoints"
          :key="item.hour"
          class="bar-col"
        >
          <view class="bar-wrap">
            <view
              class="bar"
              :style="{ height: barHeight(item.value) + 'rpx' }"
            ></view>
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
      <view v-else-if="!pcsDevices.length" class="text-muted">{{ loading ? '加载中...' : '暂无储能 PCS 设备' }}</view>
      <template v-else>
        <picker :range="pcsDevices" range-key="label" :value="pcsIndex" @change="onPcsChange">
          <view class="picker">目标站点设备：{{ pcsDevices[pcsIndex].label }} ▾</view>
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

/** 储能 PCS 设备 = 产品模板 category 为 pcs 的设备（设备行本身无类型字段），与 Web 策略面板一致 */
async function loadPcsDevices() {
  pcsError.value = ''
  try {
    const [devices, products, sites] = await Promise.all([
      getDeviceList(),
      getProducts(),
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
  padding-bottom: 40rpx;
}

.header {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  padding: 40rpx 32rpx 20rpx;
}

.hello {
  display: block;
  font-size: 38rpx;
  font-weight: 600;
}

.date {
  display: block;
  font-size: 24rpx;
  color: #999;
  margin-top: 8rpx;
}

.error-text {
  color: #ff3b30;
  font-size: 26rpx;
}

.empty-text {
  text-align: center;
  padding: 60rpx 0;
}

.picker {
  font-size: 26rpx;
  color: #333;
  padding: 12rpx 0 20rpx;
}

.grid {
  display: flex;
  flex-wrap: wrap;
  padding: 0 10rpx;
}

.grid-item {
  width: calc(50% - 40rpx);
  margin: 10rpx;
  display: flex;
  flex-direction: column;
}

.grid-label {
  font-size: 24rpx;
  color: #999;
}

.grid-value {
  font-size: 44rpx;
  font-weight: 600;
  color: #1aad19;
  margin-top: 12rpx;
}

.unit {
  font-size: 24rpx;
  color: #999;
  margin-left: 6rpx;
}

.card-title {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  font-size: 30rpx;
  font-weight: 600;
  margin-bottom: 24rpx;
}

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
  width: 16rpx;
  background: linear-gradient(180deg, #4cd964, #1aad19);
  border-radius: 8rpx 8rpx 0 0;
  min-height: 4rpx;
}

.bar-label {
  font-size: 20rpx;
  color: #999;
  margin-top: 8rpx;
}
</style>
