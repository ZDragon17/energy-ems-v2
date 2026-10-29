<template>
  <div class="login-wrap">
    <el-card class="login-card">
      <div class="brand">
        <img v-if="appStore.logoUrl" :src="appStore.logoUrl" class="brand-logo" alt="logo" />
        <div class="title">{{ appStore.systemName }}</div>
      </div>
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
        <el-form-item label="账号" prop="username">
          <el-input v-model="form.username" placeholder="请输入账号" :prefix-icon="User" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            :prefix-icon="Lock"
            show-password
            @keyup.enter="onSubmit"
          />
        </el-form-item>
        <el-button :loading="loading" type="primary" class="btn" @click="onSubmit">登 录</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { User, Lock } from '@element-plus/icons-vue'
import type { FormInstance, FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'

const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const appStore = useAppStore()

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
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #1f2d3d 0%, #2c5c97 100%);
}
.login-card {
  width: 400px;
}
.brand {
  text-align: center;
  margin-bottom: 20px;
}
.brand-logo {
  width: 40px;
  height: 40px;
  margin-bottom: 8px;
}
.title {
  font-size: 20px;
  font-weight: 600;
  color: #1f2d3d;
}
.btn {
  width: 100%;
}
</style>
