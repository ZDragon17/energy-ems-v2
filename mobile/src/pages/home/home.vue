<template>
  <view class="home">
    <!-- 顶部问候 + 天气 -->
    <view class="header">
      <view>
        <text class="hello">您好，{{ nickname }}</text>
        <text class="date">{{ today }}</text>
      </view>
      <view class="weather">
        <text class="weather-text">{{ weather.text }} {{ weather.temperature }}℃</text>
      </view>
    </view>

    <!-- 4 个数据卡片 -->
    <view class="grid">
      <view class="grid-item card">
        <text class="grid-label">今日用电量</text>
        <text class="grid-value">{{ overview.todayEnergy.toFixed(2) }}<text class="unit">kWh</text></text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">今日收益</text>
        <text class="grid-value">¥{{ overview.todayRevenue.toFixed(2) }}</text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">储能 SOC</text>
        <text class="grid-value">{{ overview.soc.toFixed(0) }}<text class="unit">%</text></text>
      </view>
      <view class="grid-item card">
        <text class="grid-label">光伏功率</text>
        <text class="grid-value">{{ overview.pvPower.toFixed(2) }}<text class="unit">kW</text></text>
      </view>
    </view>

    <!-- 近 7 天发电量柱状图（纯 div） -->
    <view class="card">
      <view class="card-title">
        <text>近 7 天发电量</text>
        <text class="text-muted">单位：kWh</text>
      </view>
      <view class="chart">
        <view
          v-for="item in generation7d"
          :key="item.date"
          class="bar-col"
        >
          <view class="bar-wrap">
            <view
              class="bar"
              :style="{ height: barHeight(item.value) + 'rpx' }"
            ></view>
          </view>
          <text class="bar-label">{{ item.date }}</text>
        </view>
      </view>
    </view>

    <!-- 快捷入口 -->
    <view class="quick card">
      <view class="quick-item" @tap="onQuickAction('charge')">
        <view class="quick-icon charge">充</view>
        <text>一键充电</text>
      </view>
      <view class="quick-item" @tap="onQuickAction('discharge')">
        <view class="quick-icon discharge">放</view>
        <text>一键放电</text>
      </view>
      <view class="quick-item" @tap="onQuickAction('stop')">
        <view class="quick-icon stop">停</view>
        <text>停止运行</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import {
  getHomeOverview,
  getGeneration7d,
  getWeather,
  remoteAction,
  type HomeOverview,
  type DayGeneration,
  type WeatherInfo
} from '@/api/home'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const nickname = computed(() => userStore.userInfo.nickname || '用户')
const today = new Date().toLocaleDateString('zh-CN', {
  year: 'numeric',
  month: 'long',
  day: 'numeric',
  weekday: 'long'
})

const overview = ref<HomeOverview>({
  todayEnergy: 0,
  todayRevenue: 0,
  soc: 0,
  pvPower: 0
})

const generation7d = ref<DayGeneration[]>([])

const weather = ref<WeatherInfo>({
  city: '',
  temperature: 0,
  text: '晴'
})

const maxValue = computed(() => {
  return generation7d.value.reduce((m, i) => Math.max(m, i.value), 0) || 1
})

function barHeight(value: number): number {
  // 最高 240rpx
  return Math.round((value / maxValue.value) * 240)
}

async function loadData() {
  try {
    const [ov, list, w] = await Promise.all([
      getHomeOverview(),
      getGeneration7d(),
      getWeather()
    ])
    overview.value = ov
    generation7d.value = list
    weather.value = w
  } catch (e) {
    console.error('load home data failed', e)
  }
}

async function onQuickAction(action: 'charge' | 'discharge' | 'stop') {
  const labelMap = { charge: '一键充电', discharge: '一键放电', stop: '停止运行' }
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '提示',
      content: `确认执行${labelMap[action]}？`,
      success: (r) => resolve(r.confirm)
    })
  })
  if (!confirmed) return
  try {
    await remoteAction(action)
    uni.showToast({ title: '指令已下发', icon: 'success' })
  } catch (e) {
    console.error('remote action failed', e)
  }
}

onMounted(() => {
  loadData()
})

// 下拉刷新
defineExpose({
  onPullDownRefresh: async () => {
    await loadData()
    uni.stopPullDownRefresh()
  }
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

.weather-text {
  font-size: 26rpx;
  color: #666;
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
  width: 32rpx;
  background: linear-gradient(180deg, #4cd964, #1aad19);
  border-radius: 8rpx 8rpx 0 0;
  min-height: 4rpx;
}

.bar-label {
  font-size: 20rpx;
  color: #999;
  margin-top: 8rpx;
}

.quick {
  display: flex;
  flex-direction: row;
  justify-content: space-around;
}

.quick-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  font-size: 26rpx;
  color: #666;
}

.quick-icon {
  width: 80rpx;
  height: 80rpx;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  font-size: 28rpx;
  margin-bottom: 12rpx;
}

.quick-icon.charge {
  background: #1aad19;
}

.quick-icon.discharge {
  background: #ff9500;
}

.quick-icon.stop {
  background: #ff3b30;
}
</style>
