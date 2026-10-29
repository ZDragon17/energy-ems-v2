<template>
  <view class="detail">
    <view class="card">
      <view class="card-title">
        <text>实时数据</text>
        <text class="text-muted">刷新于 {{ updateTime }}</text>
      </view>
      <view class="realtime">
        <view class="rt-item">
          <text class="rt-value">{{ realtime.soc.toFixed(0) }}%</text>
          <text class="rt-label">SOC</text>
        </view>
        <view class="rt-item">
          <text class="rt-value">{{ realtime.power.toFixed(2) }} kW</text>
          <text class="rt-label">功率</text>
        </view>
        <view class="rt-item">
          <text class="rt-value">{{ realtime.temperature.toFixed(1) }} ℃</text>
          <text class="rt-label">温度</text>
        </view>
      </view>
      <view class="realtime">
        <view class="rt-item">
          <text class="rt-value">{{ realtime.voltage.toFixed(1) }} V</text>
          <text class="rt-label">电压</text>
        </view>
        <view class="rt-item">
          <text class="rt-value">{{ realtime.current.toFixed(1) }} A</text>
          <text class="rt-label">电流</text>
        </view>
      </view>
    </view>

    <view class="card">
      <view class="card-title"><text>远程控制</text></view>
      <view class="control-row">
        <button class="ctrl charge" @tap="onControl('charge')">充电</button>
        <button class="ctrl discharge" @tap="onControl('discharge')">放电</button>
        <button class="ctrl stop" @tap="onControl('stop')">停机</button>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import {
  getDeviceRealtime,
  deviceControl,
  type DeviceRealtime
} from '@/api/device'

const deviceId = ref('')
const updateTime = ref('')

const realtime = ref<DeviceRealtime>({
  soc: 0,
  power: 0,
  temperature: 0,
  voltage: 0,
  current: 0
})

async function load() {
  if (!deviceId.value) return
  try {
    realtime.value = await getDeviceRealtime(deviceId.value)
    updateTime.value = new Date().toLocaleTimeString('zh-CN')
  } catch (e) {
    console.error('load realtime failed', e)
  }
}

async function onControl(action: 'charge' | 'discharge' | 'stop') {
  const labelMap = { charge: '充电', discharge: '放电', stop: '停机' }
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '远程控制',
      content: `确认下发${labelMap[action]}指令？`,
      success: (r) => resolve(r.confirm)
    })
  })
  if (!confirmed) return
  try {
    await deviceControl(deviceId.value, action)
    uni.showToast({ title: '指令已下发', icon: 'success' })
    setTimeout(() => load(), 1500)
  } catch (e) {
    console.error('control failed', e)
  }
}

onLoad((options) => {
  deviceId.value = options?.id || ''
})

onMounted(() => {
  load()
})
</script>

<style scoped>
.realtime {
  display: flex;
  flex-direction: row;
  justify-content: space-around;
  margin: 24rpx 0;
}

.rt-item {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.rt-value {
  font-size: 36rpx;
  font-weight: 600;
  color: #1aad19;
}

.rt-label {
  font-size: 24rpx;
  color: #999;
  margin-top: 8rpx;
}

.card-title {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  font-size: 30rpx;
  font-weight: 600;
}

.control-row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  margin-top: 24rpx;
}

.ctrl {
  flex: 1;
  margin: 0 12rpx;
  color: #fff;
  font-size: 28rpx;
  border-radius: 40rpx;
}

.ctrl.charge {
  background: #1aad19;
}

.ctrl.discharge {
  background: #ff9500;
}

.ctrl.stop {
  background: #ff3b30;
}
</style>
