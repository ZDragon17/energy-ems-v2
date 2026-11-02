<template>
  <view class="profile">
    <!-- 用户信息 -->
    <view class="card user-card">
      <image class="avatar" src="/static/logo.png" mode="aspectFill" />
      <view class="user-meta">
        <text class="nickname">{{ userInfo.nickname || '未设置' }}</text>
        <text class="phone text-muted">{{ maskPhone(userInfo.phone) }}</text>
      </view>
    </view>

    <!-- 通知开关 -->
    <view class="card">
      <view class="flex-between">
        <text>推送通知</text>
        <AppSwitch :checked="notify" color="#1aad19" @change="onNotifyChange" />      </view>
      <view class="flex-between row2">
        <text>告警声音</text>
        <AppSwitch :checked="sound" color="#1aad19" @change="onSoundChange" />
      </view>
    </view>

    <!-- 退出登录 -->
    <button class="btn-logout" @tap="onLogout">退出登录</button>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useUserStore } from '@/stores/user'
import AppSwitch from '@/components/AppSwitch.vue'

const userStore = useUserStore()
const userInfo = userStore.userInfo
const maskPhone = userStore.maskPhone

const notify = ref(true)
const sound = ref(false)

function onNotifyChange(value: boolean) {
  notify.value = value
  uni.setStorageSync('notify_enabled', value)
}

function onSoundChange(value: boolean) {
  sound.value = value
}

async function onLogout() {
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '提示',
      content: '确认退出登录？',
      success: (r) => resolve(r.confirm)
    })
  })
  if (!confirmed) return
  await userStore.logout()
  uni.reLaunch({ url: '/pages/login/login' })
}

onMounted(() => {
  notify.value = uni.getStorageSync('notify_enabled') !== false
  userStore.fetchProfile().catch(() => {})
})
</script>

<style scoped>
.user-card {
  display: flex;
  flex-direction: row;
  align-items: center;
}

.avatar {
  width: 120rpx;
  height: 120rpx;
  border-radius: 50%;
  background: #eee;
}

.user-meta {
  margin-left: 24rpx;
  display: flex;
  flex-direction: column;
}

.nickname {
  font-size: 34rpx;
  font-weight: 600;
}

.phone {
  margin-top: 8rpx;
}

.row2 {
  margin-top: 24rpx;
}

.btn-logout {
  margin: 60rpx 40rpx;
  background: #fff;
  color: #ff3b30;
  border-radius: 44rpx;
  font-size: 30rpx;
}
</style>
