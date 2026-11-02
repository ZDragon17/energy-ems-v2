<template>
  <div class="login-wrap" :class="{ 'has-bg': !!appStore.loginBgUrl }" :style="bgStyle">
    <div class="login-panel">
      <!-- 左侧品牌区 -->
      <div class="brand-side">
        <BrandLogo class="brand-logo" />
        <h1 class="brand-title">工商业储能<br />一体化能源管理平台</h1>
        <p class="brand-desc">峰谷套利 · 需量管理 · 光储充一体化 · 虚拟电厂聚合</p>
        <ul class="brand-points">
          <li><el-icon><Odometer /></el-icon>实时监测：秒级遥测与设备告警</li>
          <li><el-icon><Coin /></el-icon>收益可视：分时电价与账单全链路</li>
          <li><el-icon><Connection /></el-icon>VPP 聚合：可调负荷参与电网互动</li>
        </ul>
      </div>
      <!-- 右侧表单区 -->
      <div class="form-side">
        <div class="form-head">
          <span class="form-title">欢迎登录</span>
          <el-button text circle class="theme-toggle" @click="theme.toggle()">
            <el-icon><Sunny v-if="theme.theme.value === 'dark'" /><Moon v-else /></el-icon>
          </el-button>
        </div>
        <el-form ref="formRef" :model="form" :rules="rules" size="large">
          <el-form-item prop="username">
            <el-input v-model="form.username" placeholder="账号" :prefix-icon="User" />
          </el-form-item>
          <el-form-item prop="password">
            <el-input
              v-model="form.password"
              type="password"
              placeholder="密码"
              :prefix-icon="Lock"
              show-password
              @keyup.enter="onSubmit"
            />
          </el-form-item>
          <el-button :loading="loading" type="primary" class="btn" @click="onSubmit">登 录</el-button>
        </el-form>
      </div>
    </div>
    <footer class="login-footer">{{ appStore.systemName }}</footer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { User, Lock } from '@element-plus/icons-vue'
import type { FormInstance, FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/useTheme'
import BrandLogo from '@/components/BrandLogo.vue'

const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const appStore = useAppStore()
const theme = useTheme()

// 白标配了登录背景图才覆盖默认渐变；叠一层暗色遮罩，避免浅色图片上页脚看不清
const bgStyle = computed(() => {
  const url = appStore.loginBgUrl
  if (!url) return undefined
  return {
    backgroundImage: `linear-gradient(rgb(15 23 42 / 35%), rgb(15 23 42 / 35%)), url("${url.replace(/"/g, '%22')}")`,
    backgroundSize: 'cover',
    backgroundPosition: 'center'
  }
})

onMounted(() => {
  appStore.loadWhiteLabel()
})

const rules: FormRules = {
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

async function onSubmit() {
  if (!formRef.value) return
  await formRef.value.validate()
  loading.value = true
  try {
    await userStore.login(form.username, form.password)
    router.push((route.query.redirect as string) || '/dashboard')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-wrap {
  height: 100vh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 20px;
  background:
    radial-gradient(1200px 500px at 15% -10%, rgb(37 99 235 / 14%), transparent 60%),
    radial-gradient(900px 420px at 110% 110%, rgb(22 163 74 / 10%), transparent 55%),
    var(--bg-page);
  padding: 24px;
}
.login-panel {
  display: flex;
  width: 860px;
  max-width: 100%;
  min-height: 480px;
  border-radius: 14px;
  overflow: hidden;
  border: 1px solid var(--border-base);
  background: var(--bg-card);
  box-shadow: 0 12px 48px rgb(15 23 42 / 12%);
}
.brand-side {
  flex: 1;
  padding: 48px 40px;
  background: linear-gradient(160deg, var(--brand-700) 0%, var(--brand-600) 55%, #0ea5e9 130%);
  color: #fff;
  display: flex;
  flex-direction: column;
}
.brand-logo :deep(.logo-text) {
  color: #fff;
}
.brand-title {
  margin: 28px 0 0;
  font-size: 26px;
  line-height: 1.5;
  font-weight: 700;
}
.brand-desc {
  margin-top: 12px;
  font-size: 14px;
  opacity: 0.85;
}
.brand-points {
  margin: auto 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 14px;
  font-size: 13px;
  opacity: 0.92;
}
.brand-points li {
  display: flex;
  align-items: center;
  gap: 8px;
}
.form-side {
  width: 380px;
  padding: 48px 40px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}
.form-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 28px;
}
.form-title {
  font-size: 20px;
  font-weight: 600;
  color: var(--text-primary);
}
.btn {
  width: 100%;
  margin-top: 8px;
}
.login-footer {
  color: var(--text-muted);
  font-size: 12px;
}
.has-bg .login-footer {
  color: rgb(255 255 255 / 85%);
  text-shadow: 0 1px 2px rgb(0 0 0 / 50%);
}
</style>
