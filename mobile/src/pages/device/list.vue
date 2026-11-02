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
          <view class="dot" :class="d.status === 'online' ? 'online' : 'offline'"></view>
          <text class="device-name">{{ d.name }}</text>
        </view>
        <text class="text-muted">{{ d.status === 'online' ? '在线' : '离线' }}</text>
      </view>
      <view class="flex-row meta">
        <text class="text-muted">SN：{{ d.sn }}</text>
        <text class="text-muted type">{{ typeOf(d) }}</text>
      </view>
    </view>

    <view v-if="!list.length" class="empty">
      <text class="text-muted">{{ error || '暂无设备' }}</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getDeviceList, getProducts, type DeviceItem, type ProductItem } from '@/api/device'

const list = ref<DeviceItem[]>([])
const products = ref<ProductItem[]>([])
const error = ref('')

/** 设备行无类型字段，经 productId 映射产品模板 category */
function typeOf(d: DeviceItem): string {
  const map: Record<string, string> = {
    pcs: '储能',
    inverter: '光伏',
    meter: '电表',
    charger: '充电桩'
  }
  const c = products.value.find((p) => p.id === d.productId)?.category
  return c ? map[c] || c : ''
}

async function load() {
  error.value = ''
  try {
    const [devices, prods] = await Promise.all([getDeviceList(), getProducts()])
    list.value = devices
    products.value = prods
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  }
}

function goDetail(id: number) {
  uni.navigateTo({ url: `/pages/device/detail?id=${id}` })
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
  background: #ccc;
}

.device-name {
  font-size: 30rpx;
  font-weight: 600;
}

.meta {
  margin-top: 12rpx;
  justify-content: space-between;
}

.type {
  background: #f0faf0;
  color: #1aad19;
  padding: 4rpx 16rpx;
  border-radius: 8rpx;
  font-size: 22rpx;
}

.empty {
  text-align: center;
  padding: 120rpx 0;
}
</style>
