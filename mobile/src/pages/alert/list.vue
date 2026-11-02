<template>
  <view class="alert-list">
    <view
      v-for="a in list"
      :key="a.id"
      class="card alert-card"
      @tap="toggle(a)"
    >
      <view class="flex-between">
        <view class="flex-row">
          <view class="dot" :class="levelClass(a.level)"></view>
          <text class="alert-title">{{ a.levelLabel || a.level }}</text>
        </view>
        <text class="text-muted">{{ fmtTime(a.occurTime) }}</text>
      </view>
      <view class="flex-row sub">
        <text class="text-muted">{{ a.message }}</text>
        <text class="level-tag" :class="levelClass(a.level)">{{ statusText(a.status) }}</text>
      </view>
      <view v-if="a.expanded" class="detail">
        <text class="detail-text">指标 {{ a.metric || '-' }} = {{ a.value ?? '-' }}</text>
        <text
          v-if="a.status === 'active'"
          class="mark-read"
          @tap.stop="onAck(a)"
        >确认告警</text>
      </view>
    </view>

    <view v-if="!list.length" class="empty">
      <text class="text-muted">{{ error || '暂无告警' }}</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getAlertList, ackAlert, type AlertItem } from '@/api/alert'
import { fmtTime } from '@/utils/format'

interface AlertVM extends AlertItem {
  expanded: boolean
}

const list = ref<AlertVM[]>([])
const error = ref('')

async function load() {
  error.value = ''
  try {
    const res = await getAlertList()
    list.value = (res.records || []).map((i) => ({ ...i, expanded: false }))
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  }
}

function levelClass(level: string): string {
  if (level === 'urgent') return 'l1'
  if (level === 'important') return 'l2'
  return 'l3'
}

function statusText(status: string): string {
  if (status === 'active') return '未处理'
  if (status === 'ack') return '已确认'
  return '已恢复'
}

function toggle(a: AlertVM) {
  a.expanded = !a.expanded
}

async function onAck(a: AlertVM) {
  const ok = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '确认告警',
      content: '确认后该告警标记为已处理，继续？',
      success: (r) => resolve(r.confirm)
    })
  })
  if (!ok) return
  try {
    await ackAlert(a.id)
    a.status = 'ack'
    uni.showToast({ title: '已确认', icon: 'success' })
  } catch (e) {
    uni.showToast({ title: e instanceof Error ? e.message : '操作失败', icon: 'none' })
  }
}

onMounted(() => {
  load()
})
</script>

<style scoped>
.alert-card {
  display: flex;
  flex-direction: column;
}

.dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  margin-right: 12rpx;
}

.dot.l1,
.level-tag.l1 {
  background: #ff3b30;
  color: #fff;
}

.dot.l2,
.level-tag.l2 {
  background: #ff9500;
  color: #fff;
}

.dot.l3,
.level-tag.l3 {
  background: #4a90e2;
  color: #fff;
}

.alert-title {
  font-size: 30rpx;
  font-weight: 600;
}

.sub {
  margin-top: 12rpx;
  justify-content: space-between;
}

.level-tag {
  font-size: 20rpx;
  padding: 4rpx 12rpx;
  border-radius: 8rpx;
  flex-shrink: 0;
  margin-left: 16rpx;
}

.detail {
  margin-top: 20rpx;
  padding-top: 20rpx;
  border-top: 1rpx dashed #eee;
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
}

.detail-text {
  flex: 1;
  font-size: 26rpx;
  color: #666;
}

.mark-read {
  color: #1aad19;
  font-size: 26rpx;
  margin-left: 16rpx;
}

.empty {
  text-align: center;
  padding: 120rpx 0;
}
</style>
