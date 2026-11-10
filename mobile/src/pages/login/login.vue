<template>
  <view class="login-page">
    <!-- 品牌区：深蓝→品牌蓝 渐变（与 Web 登录页同语言） -->
    <view class="brand">
      <image class="logo" src="/static/logo.png" mode="aspectFit" />
      <text class="title">户用能源管理</text>
      <text class="subtitle">守护每一度绿色电力</text>
    </view>

    <!-- 表单浮层 -->
    <view class="form">
      <view class="field">
        <text class="field-label">账号</text>
        <input
          v-model="username"
          class="field-input"
          type="text"
          placeholder="请输入用户名"
          placeholder-style="color: #aeaeb2"
        />
      </view>
      <view class="field">
        <text class="field-label">密码</text>
        <input
          v-model="password"
          class="field-input"
          password
          placeholder="请输入密码"
          placeholder-style="color: #aeaeb2"
          @confirm="onSubmit"
        />
      </view>

      <button class="btn-login" :loading="loading" :disabled="loading" @tap="onSubmit">
        登 录
      </button>
    </view>

    <text class="foot">源枢能源管理平台 · 移动端</text>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const username = ref('')
const password = ref('')
const loading = ref(false)

function validate(): boolean {
  // 后端登录以用户名+口令（/api/auth/login），没有短信验证码通道
  if (!username.value.trim()) {
    uni.showToast({ title: '请输入用户名', icon: 'none' })
    return false
  }
  if (!password.value || password.value.length < 6) {
    uni.showToast({ title: '密码至少 6 位', icon: 'none' })
    return false
  }
  return true
}

async function onSubmit() {
  if (!validate()) return
  loading.value = true
  try {
    await userStore.login(username.value.trim(), password.value)
    uni.showToast({ title: '登录成功', icon: 'success' })
    // 首登/管理员重置后待改密：App 端无改密页，如实引导到 Web 端修改（不假装可改）
    if (userStore.userInfo.mustChangePassword) {
      uni.showModal({
        title: '安全提醒',
        content: '当前使用初始/重置密码，请尽快登录 Web 端个人中心修改密码。',
        showCancel: false,
        confirmText: '知道了'
      })
    }
    uni.switchTab({ url: '/pages/home/home' })
  } catch (e) {
    // 后端拒绝（账号/口令错误、限流）原样展示 message，不静默
    uni.showToast({ title: e instanceof Error ? e.message : '登录失败', icon: 'none' })
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  /* 渐变全部由品牌 token 派生（与 Web 登录页同语言） */
  background:
    radial-gradient(500rpx 320rpx at 110% -5%, rgba(255, 255, 255, 0.14), transparent 60%),
    linear-gradient(
      170deg,
      var(--brand-deep) 0%,
      var(--brand) 45%,
      var(--brand) 62%,
      var(--bg-page) 62.2%
    );
  padding: 140rpx 48rpx 0;
  display: flex;
  flex-direction: column;
}

.brand {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-bottom: 90rpx;
}

.logo {
  width: 140rpx;
  height: 140rpx;
  border-radius: 32rpx;
  background: rgba(255, 255, 255, 0.22);
  box-shadow: 0 8rpx 32rpx rgba(0, 0, 0, 0.18);
}

.title {
  font-size: 44rpx;
  font-weight: 700;
  color: #fff;
  margin-top: 28rpx;
  letter-spacing: 0.02em;
}

.subtitle {
  font-size: 26rpx;
  color: rgba(255, 255, 255, 0.85);
  margin-top: 10rpx;
}

/* 表单浮层：上半截压在渐变上，形成层次 */
.form {
  background: var(--bg-card);
  border-radius: 32rpx;
  padding: 48rpx 36rpx 44rpx;
  box-shadow: 0 12rpx 48rpx rgba(0, 0, 0, 0.12);
}

.field {
  padding: 10rpx 0 26rpx;
}

.field-label {
  display: block;
  font-size: 24rpx;
  color: var(--text-2);
  margin-bottom: 12rpx;
}

.field-input {
  height: 88rpx;
  background: var(--bg-page);
  border-radius: 16rpx;
  padding: 0 24rpx;
  font-size: 30rpx;
  color: var(--text-1);
}

.btn-login {
  margin-top: 32rpx;
  height: 92rpx;
  line-height: 92rpx;
  background: var(--brand);
  color: #fff;
  font-size: 32rpx;
  font-weight: 600;
  border-radius: 20rpx;
  box-shadow: 0 8rpx 24rpx rgba(0, 113, 227, 0.32);
}

.btn-login::after {
  border: none;
}

.foot {
  text-align: center;
  font-size: 22rpx;
  color: var(--text-3);
  margin-top: auto;
  padding: 60rpx 0 48rpx;
}
</style>
