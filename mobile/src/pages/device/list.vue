<template>
  <view class="device-list">
    <view
      v-for="d in list"
      :key="d.id"
      class="card device-card"
      @tap="goDetail(d.id)"
    >
      <view class="device-main">
        <view class="device-icon" :class="iconTone(d)">
          <uni-icons :type="iconOf(d)" size="18" :color="iconColor(iconTone(d))" />
        </view>
        <view class="device-info">
          <view class="flex-row">
            <text class="device-name">{{ d.name }}</text>
            <view class="chip" :class="d.status === 'online' ? 'success' : 'info'">
              <view class="chip-dot" />
              <text>{{ d.status === 'online' ? '在线' : '离线' }}</text>
            </view>
          </view>
          <text class="text-muted sn">SN {{ d.sn }}</text>
        </view>
        <uni-icons type="right" size="14" color="#c7c7cc" />
      </view>
    </view>

    <view v-if="!list.length" class="card">
      <view class="empty-text">{{ error || '暂无设备' }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getDeviceList, getProducts, type DeviceItem, type ProductItem } from '@/api/device'
import { BRAND, SUCCESS, WARNING, DANGER, INFO } from '@/utils/theme'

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

/** 类型图标与色调（uni-icons 可用名，见 uniicons.css） */
function iconOf(d: DeviceItem): string {
  const c = products.value.find((p) => p.id === d.productId)?.category
  const map: Record<string, string> = {
    pcs: 'settings-filled',
    inverter: 'fire',
    meter: 'bars',
    charger: 'plus-filled'
  }
  return (c && map[c]) || 'gear'
}

function iconTone(d: DeviceItem): string {
  const c = products.value.find((p) => p.id === d.productId)?.category
  const map: Record<string, string> = {
    pcs: 'brand',
    inverter: 'warning',
    meter: 'info',
    charger: 'success'
  }
  return (c && map[c]) || 'brand'
}

function iconColor(tone: string): string {
  const map: Record<string, string> = {
    success: SUCCESS,
    warning: WARNING,
    danger: DANGER,
    info: INFO,
    brand: BRAND
  }
  return map[tone] || BRAND
}

async function load() {
  error.value = ''
  try {
    const [devices, prods] = await Promise.all([
      getDeviceList(),
      // 产品接口（GET /api/devices/products）需 storage/evcs 模块权限，未开通模块的租户会 403：
      // 降级为空列表，设备行退化为默认图标/无类型标注，不影响设备列表主请求（同 home.vue 站点名降级先例）
      getProducts().catch(() => [])
    ])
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
  padding-bottom: 48rpx;
}

.device-card {
  padding: 26rpx 28rpx;
}

.device-main {
  display: flex;
  flex-direction: row;
  align-items: center;
}

/* 类型图标小色块（同色淡底，与首页 KPI 同语言） */
.device-icon {
  width: 72rpx;
  height: 72rpx;
  border-radius: 20rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.device-icon.brand {
  background: var(--brand-tint);
}
.device-icon.success {
  background: rgba(48, 177, 92, 0.12);
}
.device-icon.warning {
  background: rgba(245, 158, 11, 0.14);
}
.device-icon.info {
  background: rgba(142, 142, 147, 0.14);
}

.device-info {
  flex: 1;
  margin: 0 20rpx;
  display: flex;
  flex-direction: column;
}

.device-name {
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text-1);
  margin-right: 12rpx;
}

.sn {
  margin-top: 8rpx;
}
</style>
