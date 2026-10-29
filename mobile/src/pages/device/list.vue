<template>
  <view class="device-list">
    <view
      v-for="d in list"
      :key="d.id"
      class="card device-card"
      @tap="goDetail(d.id)"
    >
      <view class="flex-between">
        <view class="flex-row">
          <view class="dot" :class="d.online ? 'online' : 'offline'"></view>
          <text class="device-name">{{ d.name }}</text>
        </view>
        <text class="text-muted">{{ d.online ? '在线' : '离线' }}</text>
      </view>
      <view class="flex-row meta">
        <text class="text-muted">SN：{{ d.sn }}</text>
        <text class="text-muted type">{{ d.type }}</text>
      </view>
    </view>

    <view v-if="!list.length" class="empty">
      <text class="text-muted">暂无设备</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getDeviceList, type DeviceItem } from '@/api/device'

const list = ref<DeviceItem[]>([])

async function load() {
  try {
    list.value = await getDeviceList()
  } catch (e) {
    console.error('load device list failed', e)
  }
}

function goDetail(id: string) {
  uni.navigateTo({ url: `/src/pages/device/detail?id=${id}` })
}

onMounted(() => {
  load()
})
</script>

<style scoped>
.device-list {
  padding-bottom: 40rpx;
}

.device-card {
  display: flex;
  flex-direction: column;
}

.dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  margin-right: 12rpx;
}

.dot.online {
  background: #1aad19;
}

.dot.offline {
  background: #bbb;
}

.device-name {
  font-size: 32rpx;
  font-weight: 600;
}

.meta {
  margin-top: 16rpx;
  justify-content: space-between;
}

.type {
  margin-left: 20rpx;
}

.empty {
  text-align: center;
  padding: 120rpx 0;
}
</style>
