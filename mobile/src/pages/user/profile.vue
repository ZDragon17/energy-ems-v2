<template>
  <view class="profile">
    <!-- 用户信息 -->
    <view class="card user-card">
      <view class="avatar-wrap">
        <image class="avatar" src="/static/logo.png" mode="aspectFill" />
      </view>
      <view class="user-meta">
        <text class="nickname">{{ userInfo.nickname || userInfo.username || '未设置' }}</text>
        <text class="phone text-muted">{{ maskPhone(userInfo.phone) }}</text>
      </view>
    </view>

    <!-- 退出登录 -->
    <button class="btn-logout" @tap="onLogout">退出登录</button>
  </view>
</template>

<script setup lang="ts">
import { onMounted } from 'vue'
import { storeToRefs } from 'pinia'
import { useUserStore } from '@/stores/user'
import { errMsg } from '@/api/request'

const userStore = useUserStore()
// storeToRefs 保响应性：直接解构 ref 会丢失响应性，fetchProfile() 更新后页面不重渲染
// （实测「我的」页 nickname 恒为「未设置」）；maskPhone 是普通函数不走 ref
const { userInfo } = storeToRefs(userStore)
const maskPhone = userStore.maskPhone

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
  // M2-09：静默吞错会让昵称/手机号加载失败时页面一直显示「未设置」而无任何解释
  userStore.fetchProfile().catch((e) => {
    uni.showToast({ title: errMsg(e) || '个人信息加载失败', icon: 'none' })
  })
})
</script>

<style scoped>
.user-card {
  display: flex;
  flex-direction: row;
  align-items: center;
  padding: 32rpx 28rpx;
}

/* 头像：品牌渐变光环 */
.avatar-wrap {
  padding: 6rpx;
  border-radius: 50%;
  background: linear-gradient(135deg, var(--brand), var(--brand-deep));
}

.avatar {
  width: 116rpx;
  height: 116rpx;
  border-radius: 50%;
  background: #eee;
  border: 6rpx solid #fff;
}

.user-meta {
  margin-left: 28rpx;
  display: flex;
  flex-direction: column;
}

.nickname {
  font-size: 36rpx;
  font-weight: 700;
  color: var(--text-1);
}

.phone {
  margin-top: 10rpx;
}

.btn-logout {
  margin: 60rpx 40rpx;
  background: var(--bg-card);
  color: var(--danger-text);
  border-radius: 24rpx;
  font-size: 30rpx;
  font-weight: 500;
  box-shadow: 0 2rpx 6rpx rgba(0, 0, 0, 0.03), 0 8rpx 24rpx rgba(0, 0, 0, 0.04);
}

.btn-logout::after {
  border: none;
}
</style>
