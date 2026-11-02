<template>
  <view class="report">
    <!-- 站点选择 + 日/月切换 -->
    <view class="tabs card">
      <view class="tab" :class="{ active: type === 'day' }" @tap="switchType('day')">日收益</view>
      <view class="tab" :class="{ active: type === 'month' }" @tap="switchType('month')">月账单</view>
    </view>

    <view v-if="error" class="card error-text">{{ error }}</view>

    <!-- 汇总（口径：当前列表合计，冲正行与原行同日相抵） -->
    <view class="card summary">
      <view>
        <text class="sum-label">{{ type === 'day' ? '区间收益合计' : '账单合计' }}</text>
        <text class="sum-value">¥{{ fmt2(totalRevenue) }}</text>
      </view>
      <view>
        <!-- 日收益记录无电量字段（RevenueDaily 只有金额），日模式展示套利合计而非假 0 电量 -->
        <text class="sum-label">{{ type === 'day' ? '区间套利合计' : '电量合计' }}</text>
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
          <text class="text-muted">{{ b.label }}</text>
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

const breakdown = computed(() => {
  const last = daily.value[0]
  if (!last) return []
  return [
    { label: '峰谷套利', value: last.arbitrageFee || 0, color: '#1aad19' },
    { label: '需量节省', value: last.demandSaveFee || 0, color: '#4a90e2' },
    { label: '充电收入', value: last.chargeFee || 0, color: '#ff9500' }
  ]
})

function fmt2(n?: number): string {
  return (n || 0).toFixed(2)
}

async function load() {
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
    if (type.value === 'day') {
      daily.value = await getDailyRevenueList(siteId.value)
    } else {
      monthly.value = await getMonthlyBills(siteId.value)
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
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
.tabs {
  display: flex;
  flex-direction: row;
  padding: 8rpx;
}

.tab {
  flex: 1;
  text-align: center;
  padding: 16rpx 0;
  border-radius: 12rpx;
  color: #666;
  font-size: 28rpx;
}

.tab.active {
  background: #1aad19;
  color: #fff;
}

.summary {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
}

.sum-label {
  display: block;
  font-size: 24rpx;
  color: #999;
}

.sum-value {
  display: block;
  font-size: 36rpx;
  font-weight: 600;
  color: #1aad19;
  margin-top: 8rpx;
}

.card-title {
  font-size: 30rpx;
  font-weight: 600;
  margin-bottom: 24rpx;
}

.legend-color {
  width: 20rpx;
  height: 20rpx;
  border-radius: 4rpx;
  margin-right: 12rpx;
}

.row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  padding: 16rpx 0;
  border-bottom: 1rpx solid #f5f5f5;
  font-size: 26rpx;
}

.row:last-child {
  border-bottom: none;
}

.row-period {
  font-weight: 600;
}

.row-energy {
  display: block;
  margin-top: 6rpx;
  font-size: 22rpx;
}

.row-revenue {
  color: #1aad19;
  font-weight: 600;
}

.error-text {
  color: #ff3b30;
  font-size: 26rpx;
}

.empty-text {
  text-align: center;
  padding: 60rpx 0;
}
</style>
