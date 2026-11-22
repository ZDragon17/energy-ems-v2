<template>
  <view class="report">
    <!-- 站点选择（复核 R08：此前固定取第一个站点，多站点账号无法查看其他站点收益；
         后端 /api/sites 只返回可见站点，越权站点天然不可选） -->
    <view class="card site-card">
      <picker mode="selector" :range="siteNames" @change="onSiteChange">
        <view class="site-row">
          <text class="text-secondary">当前站点</text>
          <view class="site-pick">
            <text class="site-name">{{ siteName }}</text>
            <text v-if="sites.length > 1" class="site-arrow">›</text>
          </view>
        </view>
      </picker>
    </view>

    <!-- 日/月切换：iOS 分段控件样式（灰轨道 + 白色活动块） -->
    <view class="card seg-card">
      <view class="seg">
        <view class="seg-pill" :style="{ transform: `translateX(${type === 'day' ? 0 : 100}%)` }" />
        <view class="seg-item" :class="{ active: type === 'day' }" @tap="switchType('day')">日收益</view>
        <view class="seg-item" :class="{ active: type === 'month' }" @tap="switchType('month')">月账单</view>
      </view>
    </view>

    <view v-if="error" class="card error-text">{{ error }}</view>

    <!-- 汇总（口径：当前列表合计，冲正行与原行同日相抵） -->
    <view class="card summary">
      <view class="sum-block">
        <!-- 接口单页固定取 31 条：合计口径是「最近 31 天」，标「区间」会让用户以为覆盖任意所选范围；
             月账单展示实际加载月数，合计与明细范围一致（复核 R08 区间口径） -->
        <text class="sum-label">{{ type === 'day' ? '近31天收益合计' : `账单合计（${monthly.length} 个月）` }}</text>
        <text class="sum-value">¥{{ fmt2(totalRevenue) }}</text>
      </view>
      <view class="sum-block right">
        <!-- 日收益记录无电量字段（RevenueDaily 只有金额），日模式展示套利合计而非假 0 电量 -->
        <text class="sum-label">{{ type === 'day' ? '近31天套利合计' : '电量合计' }}</text>
        <text class="sum-value">
          {{ type === 'day' ? '¥' + fmt2(totalArbitrage) : fmt2(totalEnergy) + ' kWh' }}
        </text>
      </view>
    </view>

    <!-- 收益构成（最近一日 / 最近一月） -->
    <view v-if="type === 'day' && breakdown.length" class="card">
      <view class="card-title"><text>最近一日构成</text></view>
      <view v-for="b in breakdown" :key="b.label" class="row">
        <view class="flex-row">
          <view class="legend-color" :style="{ background: b.color }"></view>
          <text class="text-secondary">{{ b.label }}</text>
        </view>
        <text class="row-revenue">¥{{ fmt2(b.value) }}</text>
      </view>
    </view>

    <!-- 明细列表 -->
    <view class="card">
      <view class="card-title"><text>明细</text></view>
      <view v-if="!rows.length" class="text-muted empty-text">{{ loading ? '加载中...' : '暂无数据' }}</view>
      <view v-for="item in rows" :key="item.key" class="row">
        <view>
          <text class="row-period">{{ item.period }}</text>
          <text class="text-muted row-energy">{{ item.sub }}</text>
        </view>
        <text class="row-revenue">{{ item.amount }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { onPullDownRefresh } from '@dcloudio/uni-app'
import {
  getSites,
  getDailyRevenueList,
  getMonthlyBills,
  type RevenueDaily,
  type BillMonthly,
  type SiteItem
} from '@/api/revenue'

const type = ref<'day' | 'month'>('day')
const loading = ref(false)
const error = ref('')
const siteId = ref(0)

const daily = ref<RevenueDaily[]>([])
const monthly = ref<BillMonthly[]>([])
const sites = ref<SiteItem[]>([])

/** 请求序号：切换站点/模式期间，旧请求的迟到响应直接丢弃（复核 R08 竞态覆盖） */
let requestSeq = 0

/** 当前站点名（选择器展示；无站点时空串） */
const siteName = computed(() => sites.value.find((s) => s.id === siteId.value)?.name || '--')
const siteNames = computed(() => sites.value.map((s) => s.name))

function onSiteChange(e: { detail: { value: number | string } }) {
  const idx = Number(e.detail?.value ?? -1)
  const target = sites.value[idx]
  if (!target || target.id === siteId.value) return
  siteId.value = target.id
  load()
}

/** 无站点数据时不展示明细，避免把别的租户的合计误读为自己的 */
const rows = computed(() => {
  if (type.value === 'day') {
    return daily.value.map((d) => ({
      key: 'd' + d.id,
      period: d.revenueDate,
      sub: `套利 ¥${fmt2(d.arbitrageFee)} · 需量 ¥${fmt2(d.demandSaveFee)}`,
      amount: `¥${fmt2(d.total)}`
    }))
  }
  return monthly.value.map((b) => ({
    key: 'm' + b.id,
    period: b.billMonth,
    sub: `电量 ${fmt2(b.kwh)} kWh`,
    amount: `¥${fmt2(b.totalFee)}`
  }))
})

const totalRevenue = computed(() =>
  type.value === 'day'
    ? daily.value.reduce((s, d) => s + (d.total || 0), 0)
    : monthly.value.reduce((s, b) => s + (b.totalFee || 0), 0)
)

const totalEnergy = computed(() =>
  type.value === 'day' ? 0 : monthly.value.reduce((s, b) => s + (b.kwh || 0), 0)
)

const totalArbitrage = computed(() =>
  daily.value.reduce((s, d) => s + (d.arbitrageFee || 0), 0)
)

/** 构成图例色：引用全局 CSS 变量（inline style 支持 var()），与 token 同源不漂移 */
const breakdown = computed(() => {
  const last = daily.value[0]
  if (!last) return []
  return [
    { label: '峰谷套利', value: last.arbitrageFee || 0, color: 'var(--brand)' },
    { label: '需量节省', value: last.demandSaveFee || 0, color: 'var(--success)' },
    { label: '充电收入', value: last.chargeFee || 0, color: 'var(--warning)' }
  ]
})

// 复审 M2-16：后端缺省字段按口径显示 '--'（不把「没有这项收入」伪装成 0.00，
// 与 utils/format.ts fmtNum 口径对齐）
function fmt2(n?: number | null): string {
  return n == null ? '--' : n.toFixed(2)
}

async function load() {
  const seq = ++requestSeq
  loading.value = true
  error.value = ''
  try {
    if (!sites.value.length) {
      const res = await getSites()
      sites.value = res.records || []
      siteId.value = sites.value[0]?.id || 0
    }
    if (!siteId.value) {
      error.value = '当前账号没有可见站点'
      return
    }
    const targetSite = siteId.value
    if (type.value === 'day') {
      const list = await getDailyRevenueList(targetSite)
      if (seq !== requestSeq) return // 旧请求迟到：已切换站点/模式，丢弃
      daily.value = list
    } else {
      const bills = await getMonthlyBills(targetSite)
      if (seq !== requestSeq) return
      monthly.value = bills
    }
  } catch (e) {
    if (seq !== requestSeq) return
    // 复审 M2-03：新站点加载失败必须清掉上一站点的资金数据——否则错误条下
    // 仍渲染旧站合计/明细，金额归属错位
    daily.value = []
    monthly.value = []
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

function switchType(t: 'day' | 'month') {
  if (type.value === t) return
  type.value = t
  load()
}

onMounted(() => {
  load()
})

onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})
</script>

<style scoped>
.site-card {
  padding: 22rpx 24rpx;
}

.site-row {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.site-pick {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8rpx;
}

.site-name {
  font-size: 28rpx;
  font-weight: 600;
  color: var(--text-1);
}

.site-arrow {
  font-size: 32rpx;
  color: var(--text-3);
}

.seg-card {
  padding: 12rpx;
}

/* iOS 分段控件：灰轨道 + 白色滑动块 + 投影 */
.seg {
  position: relative;
  display: flex;
  flex-direction: row;
  background: var(--bg-page);
  border-radius: 16rpx;
  padding: 6rpx;
}

.seg-pill {
  position: absolute;
  top: 6rpx;
  left: 6rpx;
  width: calc(50% - 6rpx);
  height: calc(100% - 12rpx);
  background: var(--bg-card);
  border-radius: 12rpx;
  box-shadow: 0 2rpx 8rpx rgba(0, 0, 0, 0.1);
  transition: transform 0.22s cubic-bezier(0.25, 0.8, 0.25, 1);
}

.seg-item {
  position: relative;
  flex: 1;
  text-align: center;
  padding: 16rpx 0;
  color: var(--text-2);
  font-size: 28rpx;
  z-index: 1;
  transition: color 0.18s ease;
}

.seg-item.active {
  color: var(--text-1);
  font-weight: 600;
}

.summary {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
}

.sum-block {
  flex: 1;
}

.sum-block.right {
  text-align: right;
}

.sum-label {
  display: block;
  font-size: 24rpx;
  color: var(--text-3);
}

.sum-value {
  display: block;
  font-size: 38rpx;
  font-weight: 700;
  color: var(--text-1);
  margin-top: 10rpx;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.01em;
}

.legend-color {
  width: 20rpx;
  height: 20rpx;
  border-radius: 6rpx;
  margin-right: 12rpx;
}

.row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  padding: 18rpx 0;
  border-bottom: 1rpx solid var(--hairline);
  font-size: 26rpx;
}

.row:last-child {
  border-bottom: none;
}

.row-period {
  font-weight: 600;
  color: var(--text-1);
}

.row-energy {
  display: block;
  margin-top: 6rpx;
  font-size: 22rpx;
}

.row-revenue {
  color: var(--text-1);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
</style>
