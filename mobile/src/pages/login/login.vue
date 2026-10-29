<template>
  <view class="login-page">
    <view class="header">
      <image class="logo" src="/static/logo.png" mode="aspectFit" />
      <text class="title">户用能源管理</text>
      <text class="subtitle">守护每一度绿色电力</text>
    </view>

    <view class="form">
      <view class="input-row">
        <text class="label">手机号</text>
        <input
          v-model="phone"
          class="input"
          type="number"
          maxlength="11"
          placeholder="请输入手机号"
        />
      </view>
      <view class="input-row">
        <text class="label">密码</text>
        <input
          v-model="password"
          class="input"
          password
          placeholder="请输入密码"
          @confirm="onSubmit"
        />
      </view>

      <button
        class="btn-login"
        :loading="loading"
        :disabled="loading"
        @tap="onSubmit"
      >
        登 录
      </button>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const phone = ref('')
const password = ref('')
const loading = ref(false)

function validate(): boolean {
  if (!/^1\d{10}$/.test(phone.value)) {
    uni.showToast({ title: '请输入正确的手机号', icon: 'none' })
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
    await userStore.login(phone.value, password.value)
    uni.showToast({ title: '登录成功', icon: 'success' })
    uni.switchTab({ url: '/src/pages/home/home' })
  } catch (e) {
    console.error('login failed', e)
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  background: linear-gradient(180deg, #1aad19 0%, #f5f6f8 40%);
  padding: 120rpx 48rpx 0;
}

.header {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-bottom: 80rpx;
}

.logo {
  width: 140rpx;
  height: 140rpx;
  border-radius: 30rpx;
  background: rgba(255, 255, 255, 0.3);
}

.title {
  font-size: 44rpx;
  font-weight: 600;
  color: #fff;
  margin-top: 24rpx;
}

.subtitle {
  font-size: 26rpx;
  color: rgba(255, 255, 255, 0.85);
  margin-top: 8rpx;
}

.form {
  background: #fff;
  border-radius: 24rpx;
  padding: 48rpx 32rpx;
}

.input-row {
  display: flex;
  flex-direction: row;
  align-items: center;
  border-bottom: 1rpx solid #eee;
  padding: 20rpx 0;
}

.label {
  width: 140rpx;
  color: #333;
}

.input {
  flex: 1;
  font-size: 30rpx;
}

.btn-login {
  margin-top: 48rpx;
  background: #1aad19;
  color: #fff;
  font-size: 32rpx;
  border-radius: 44rpx;
}
</style>
