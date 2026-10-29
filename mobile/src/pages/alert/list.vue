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
          <text class="alert-title">{{ a.title }}</text>
        </view>
        <text class="text-muted">{{ a.occurTime }}</text>
      </view>
      <view class="flex-row sub">
        <text class="text-muted">{{ a.deviceName }}</text>
        <text class="level-tag" :class="levelClass(a.level)">{{ levelText(a.level) }}</text>
      </view>
      <view v-if="a.expanded" class="detail">
        <text class="detail-text">{{ a.content }}</text>
        <text v-if="!a.read" class="mark-read" @tap.stop="onRead(a)">标记已读</text>
      </view>
    </view>

    <view v-if="!list.length" class="empty">
      <text class="text-muted">暂无告警</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getAlertList, readAlert, type AlertItem, type AlertLevel } from '@/api/alert'

interface AlertVM extends AlertItem {
  expanded: boolean
}

const list = ref<AlertVM[]>([])

async function load() {
  try {
    const res = await getAlertList()
    list.value = res.map((i) => ({ ...i, expanded: false }))
  } catch (e) {
    console.error('load alert failed', e)
  }
}

function levelClass(level: AlertLevel): string {
  if (level === 1) return 'l1'
  if (level === 2) return 'l2'
  return 'l3'
}

function levelText(level: AlertLevel): string {
  if (level === 1) return '紧急'
  if (level === 2) return '重要'
  return '提示'
}

function toggle(a: AlertVM) {
  a.expanded = !a.expanded
}

async function onRead(a: AlertVM) {
  try {
    await readAlert(a.id)
    a.read = true
    uni.showToast({ title: '已标记', icon: 'success' })
  } catch (e) {
    console.error('read alert failed', e)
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
