<template>
  <view class="report">
    <!-- 日/月切换 -->
    <view class="tabs card">
      <view
        class="tab"
        :class="{ active: type === 'day' }"
        @tap="switchType('day')"
      >日收益</view>
      <view
        class="tab"
        :class="{ active: type === 'month' }"
        @tap="switchType('month')"
      >月收益</view>
    </view>

    <!-- 汇总 -->
    <view class="card summary">
      <view>
        <text class="sum-label">总收益</text>
        <text class="sum-value">¥{{ summary.totalRevenue.toFixed(2) }}</text>
      </view>
      <view>
        <text class="sum-label">总发电量</text>
        <text class="sum-value">{{ summary.totalEnergy.toFixed(2) }} kWh</text>
      </view>
    </view>

    <!-- 饼图占比（用 div 模拟环形） -->
    <view class="card">
      <view class="card-title"><text>收益构成占比</text></view>
      <view class="pie-wrap">
        <view class="pie">
          <view class="pie-hole">
            <text class="pie-center-label">收益</text>
            <text class="pie-center-value">¥{{ summary.totalRevenue.toFixed(2) }}</text>
          </view>
        </view>
        <view class="legend">
          <view class="legend-item">
            <view class="legend-color" style="background:#1aad19"></view>
            <text class="text-muted">自用电费 {{ (summary.selfUseRatio * 100).toFixed(1) }}%</text>
          </view>
          <view class="legend-item">
            <view class="legend-color" style="background:#4a90e2"></view>
            <text class="text-muted">上网电费 {{ (summary.gridFeedRatio * 100).toFixed(1) }}%</text>
          </view>
          <view class="legend-item">
            <view class="legend-color" style="background:#ff9500"></view>
            <text class="text-muted">补贴 {{ (summary.subsidyRatio * 100).toFixed(1) }}%</text>
          </view>
        </view>
      </view>
    </view>

    <!-- 列表 -->
    <view class="card">
      <view class="card-title"><text>明细</text></view>
      <view v-for="item in list" :key="item.period" class="row">
        <view>
          <text class="row-period">{{ item.period }}</text>
          <text class="text-muted row-energy">{{ item.energy.toFixed(2) }} kWh</text>
        </view>
        <text class="row-revenue">¥{{ item.revenue.toFixed(2) }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import {
  getRevenueReport,
  type RevenueItem,
  type RevenueSummary
} from '@/api/revenue'

const type = ref<'day' | 'month'>('day')
const list = ref<RevenueItem[]>([])
const summary = ref<RevenueSummary>({
  totalEnergy: 0,
  totalRevenue: 0,
  selfUseRatio: 0,
  gridFeedRatio: 0,
  subsidyRatio: 0
})

async function load() {
  try {
    const res = await getRevenueReport(type.value)
    list.value = res.list
    summary.value = res.summary
  } catch (e) {
    console.error('load revenue failed', e)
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

.pie-wrap {
  display: flex;
  flex-direction: row;
  align-items: center;
}

.pie {
  width: 200rpx;
  height: 200rpx;
  border-radius: 50%;
  background: conic-gradient(
    #1aad19 0% 50%,
    #4a90e2 50% 80%,
    #ff9500 80% 100%
  );
  display: flex;
  align-items: center;
  justify-content: center;
}

.pie-hole {
  width: 120rpx;
  height: 120rpx;
  border-radius: 50%;
  background: #fff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
}

.pie-center-label {
  font-size: 20rpx;
  color: #999;
}

.pie-center-value {
  font-size: 24rpx;
  font-weight: 600;
}

.legend {
  flex: 1;
  margin-left: 32rpx;
}

.legend-item {
  display: flex;
  flex-direction: row;
  align-items: center;
  margin-bottom: 16rpx;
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
  padding: 20rpx 0;
  border-bottom: 1rpx solid #f0f0f0;
}

.row:last-child {
  border-bottom: none;
}

.row-period {
  font-size: 28rpx;
  margin-right: 16rpx;
}

.row-energy {
  font-size: 24rpx;
}

.row-revenue {
  font-size: 30rpx;
  color: #1aad19;
  font-weight: 600;
}
</style>
