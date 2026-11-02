<template>
  <view class="detail">
    <view class="card">
      <view class="card-title">
        <text>{{ device?.name || '设备详情' }}</text>
        <text class="text-muted">{{ device?.status === 'online' ? '在线' : '离线' }}</text>
      </view>
      <view v-if="device" class="flex-row meta">
        <text class="text-muted">SN：{{ device.sn }}</text>
        <text class="text-muted">心跳：{{ fmtTime(device.lastHeartbeat) || '-' }}</text>
      </view>
      <view v-if="error" class="error-text">{{ error }}</view>
    </view>

    <!-- 设备影子：后端物模型属性名不固定，逐项罗列 -->
    <view class="card">
      <view class="card-title">
        <text>实时状态</text>
        <text class="text-muted">刷新于 {{ updateTime || '-' }}</text>
      </view>
      <view v-if="!entries.length" class="text-muted empty-text">
        {{ stateLoading ? '加载中...' : '暂无实时数据（设备未上报或离线）' }}
      </view>
      <view v-for="e in entries" :key="e.key" class="state-row">
        <text class="text-muted">{{ e.key }}</text>
        <text class="state-value">{{ e.value }}</text>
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
import { onLoad } from '@dcloudio/uni-app'
import { getDevice, getDeviceState, getProducts, type DeviceItem, type ProductItem } from '@/api/device'
import { fmtTime } from '@/utils/format'
import StrategySwitch from '@/components/StrategySwitch.vue'

const deviceId = ref(0)
const device = ref<DeviceItem | null>(null)
const products = ref<ProductItem[]>([])
const state = ref<Record<string, unknown>>({})
const stateLoading = ref(false)
const updateTime = ref('')
const error = ref('')

const isPcs = computed(() =>
  products.value.some((p) => p.id === device.value?.productId && p.category === 'pcs')
)

const entries = computed(() =>
  Object.entries(state.value).map(([key, value]) => ({
    key,
    value: typeof value === 'object' ? JSON.stringify(value) : String(value ?? '-')
  }))
)

async function load() {
  if (!deviceId.value) return
  error.value = ''
  try {
    device.value = await getDevice(deviceId.value)
    products.value = await getProducts()
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  }
  stateLoading.value = true
  try {
    state.value = await getDeviceState(deviceId.value)
    updateTime.value = new Date().toLocaleTimeString('zh-CN')
  } catch {
    state.value = {}
  } finally {
    stateLoading.value = false
  }
}

onLoad((options) => {
  deviceId.value = Number(options?.id || 0)
})

onMounted(() => {
  load()
})
</script>

<style scoped>
.meta {
  margin-top: 12rpx;
  justify-content: space-between;
}

.card-title {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  font-size: 30rpx;
  font-weight: 600;
}

.state-row {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  padding: 16rpx 0;
  border-bottom: 1rpx solid #f5f5f5;
  font-size: 26rpx;
}

.state-row:last-child {
  border-bottom: none;
}

.state-value {
  font-weight: 600;
  color: #1aad19;
}

.error-text {
  color: #ff3b30;
  font-size: 26rpx;
  margin-top: 12rpx;
}

.empty-text {
  text-align: center;
  padding: 40rpx 0;
}
</style>
