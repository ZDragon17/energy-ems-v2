<template>
  <view class="device-list">
    <view v-for="group in grouped" :key="group.siteId" class="site-group">
      <view class="site-head">
        <text class="site-name">{{ group.siteName }}</text>
        <text class="text-muted">{{ group.items.length }} 台设备</text>
      </view>
      <view
        v-for="d in group.items"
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
    </view>

    <view v-if="!list.length" class="card">
      <view class="empty-text">{{ loading ? '加载中...' : (error || '当前站点暂无设备') }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onPullDownRefresh } from '@dcloudio/uni-app'
import { ref, computed, onMounted } from 'vue'
import { getDeviceList, getProducts, type DeviceItem, type ProductItem } from '@/api/device'
import { getSites, type SiteItem } from '@/api/revenue'
import { BRAND, SUCCESS, WARNING, DANGER, INFO } from '@/utils/theme'

const list = ref<DeviceItem[]>([])
const products = ref<ProductItem[]>([])
const error = ref('')
// 复审 M2-06：空态与加载态区分（此前首屏渲染前闪「暂无设备」）
const sites = ref<SiteItem[]>([])
/** 按站点分组：租户 → 站点 → 设备的层级在移动端同样可见 */
const grouped = computed(() => {
  const names = new Map(sites.value.map((s) => [s.id, s.name]))
  const groups = new Map<number, { siteId: number; siteName: string; items: DeviceItem[] }>()
  for (const d of list.value) {
    const id = d.siteId || 0
    if (!groups.has(id)) groups.set(id, { siteId: id, siteName: names.get(id) || `站点 #${id}`, items: [] })
    groups.get(id)?.items.push(d)
  }
  return [...groups.values()]
})
const loading = ref(false)

/** 设备行无类型字段，经 productId 映射产品模板 category */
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
  loading.value = true
  try {
    const [devices, prods, sitePage] = await Promise.all([
      getDeviceList(),
      // 产品接口需 storage/evcs 模块权限，未开通模块的租户会 403：降级为空数组按空处理
      getProducts().catch(() => []),
      getSites().catch(() => ({ records: [] as SiteItem[] }))
    ])
    list.value = devices
    sites.value = sitePage.records
    products.value = prods
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function goDetail(id: number) {
  uni.navigateTo({ url: `/pages/device/detail?id=${id}` })
}

onMounted(() => {
  load()
})

// 复审 M2-07：设备为 tab 常驻页且状态终身不变——补下拉刷新（pages.json 已同步开启）
onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})
</script>

<style scoped>
.device-list {
  padding-bottom: 48rpx;
}
.site-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 28rpx 28rpx 12rpx;
}

.site-name {
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text-1);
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
