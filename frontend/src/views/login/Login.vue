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
            <el-input v-model="form.username" placeholder="账号" :prefix-icon="User" @keyup.enter="onSubmit" />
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
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/useTheme'
import BrandLogo from '@/components/BrandLogo.vue'
import { SESSION_EXPIRED_FLAG } from '@/api/request'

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
  // 会话过期硬跳而来：拦截器无法在跳转前弹提示（页面随即重载），标记转交此处展示
  if (sessionStorage.getItem(SESSION_EXPIRED_FLAG)) {
    sessionStorage.removeItem(SESSION_EXPIRED_FLAG)
    ElMessage.warning('登录已过期，请重新登录')
  }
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
      // 落地页分流：redirect 优先；admin 优先落 /platform（平台视角），客户按场景分流。
      // 超管（平台运营方）不被站点级 redirect 拽回客户视角：如此前访问 /dashboard 被守卫踢回登录，
      // 重登后应固定落平台概览，而非回到工商储站点页；仅平台级路由（/platform /bigscreen /admin/**）才回跳。
      const redirect = route.query.redirect as string | undefined
      const scene = userStore.currentScene
      // 记忆场景命中（上次进过且仍开通）：不再弹选择页，直接回到该场景
      const sceneRemembered = !!scene && userStore.activeScene === scene.key
      if (redirect && !userStore.isSuperAdmin) {
        router.push(redirect)
      } else if (userStore.isAdmin && userStore.menuPaths.includes('/platform')) {
        router.push('/platform')
      } else if (userStore.needsScenePicker && !sceneRemembered) {
        // 多场景租户首次登录（或上次场景已失效）：先进场景选择页
        router.push('/scene')
      } else if (scene) {
        router.push(scene.home)
      } else {
        const { fallbackRoute } = await import('@/router')
        router.push(fallbackRoute(userStore) ?? '/dashboard')
      }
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
    radial-gradient(1200px 500px at 15% -10%, color-mix(in srgb, var(--brand-600) 10%, transparent), transparent 60%),
    radial-gradient(900px 420px at 110% 110%, color-mix(in srgb, var(--success-500) 7%, transparent), transparent 55%),
    var(--bg-page);
  padding: 24px;
}
.login-panel {
  display: flex;
  width: 880px;
  max-width: 100%;
  min-height: 500px;
  border-radius: 20px;
  overflow: hidden;
  border: 1px solid var(--border-base);
  background: var(--bg-card);
  box-shadow: 0 2px 6px rgb(0 0 0 / 4%), 0 24px 80px rgb(0 0 0 / 14%);
}
.brand-side {
  flex: 1;
  padding: 52px 44px;
  /* 渐变停靠点全部由品牌 token 派生（复审意见：不写死 hex），深蓝起点加深 22%、终点借图表青 */
  background:
    radial-gradient(600px 320px at 110% -10%, rgb(255 255 255 / 14%), transparent 60%),
    linear-gradient(
      160deg,
      color-mix(in srgb, var(--brand-700) 78%, black) 0%,
      var(--brand-600) 52%,
      color-mix(in srgb, var(--chart-5) 70%, var(--brand-600)) 135%
    );
  color: #fff;
  display: flex;
  flex-direction: column;
}
.brand-logo :deep(.logo-text) {
  color: #fff;
}
.brand-title {
  margin: 32px 0 0;
  font-size: 27px;
  line-height: 1.45;
  font-weight: 700;
  letter-spacing: 0.01em;
}
.brand-desc {
  margin-top: 12px;
  font-size: 14px;
  opacity: 0.82;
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
  gap: 9px;
}
.form-side {
  width: 380px;
  padding: 52px 44px;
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
  font-size: 21px;
  font-weight: 650;
  letter-spacing: -0.01em;
  color: var(--text-primary);
}
.btn {
  width: 100%;
  margin-top: 8px;
  height: 42px;
  font-size: 15px;
  border-radius: 10px;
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
