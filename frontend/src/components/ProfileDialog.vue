<template>
  <el-dialog v-model="visible" title="个人中心" width="480px" :close-on-click-modal="false" append-to-body>
    <el-tabs v-model="activeTab">
      <el-tab-pane label="基本信息" name="profile">
        <el-form label-width="80px" style="max-width: 420px">
          <el-form-item label="用户名">
            <el-input :model-value="userStore.userInfo.username" disabled />
          </el-form-item>
          <el-form-item label="昵称">
            <el-input v-model="form.nickname" maxlength="30" placeholder="显示名称" />
          </el-form-item>
          <el-form-item label="手机号">
            <el-input v-model="form.phone" maxlength="20" placeholder="联系方式（可选）" />
          </el-form-item>
          <el-form-item label="邮箱">
            <el-input v-model="form.email" maxlength="64" placeholder="联系邮箱（可选）" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click="saveProfile">保存</el-button>
          </el-form-item>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="修改密码" name="password">
        <el-form label-width="90px" style="max-width: 420px">
          <el-form-item label="原密码">
            <el-input v-model="pwd.oldPassword" type="password" show-password placeholder="当前登录密码" />
          </el-form-item>
          <el-form-item label="新密码">
            <el-input v-model="pwd.newPassword" type="password" show-password placeholder="至少 6 位" />
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input v-model="pwd.confirm" type="password" show-password placeholder="再次输入新密码" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="changing" @click="savePassword">修改密码</el-button>
          </el-form-item>
        </el-form>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { changePassword, updateProfile } from '@/api/auth'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: boolean): void }>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const userStore = useUserStore()
const activeTab = ref('profile')
const saving = ref(false)
const changing = ref(false)
const form = reactive({ nickname: '', phone: '', email: '' })
const pwd = reactive({ oldPassword: '', newPassword: '', confirm: '' })

watch(visible, (v) => {
  if (v) {
    activeTab.value = 'profile'
    form.nickname = userStore.userInfo.nickname || ''
    form.phone = userStore.userInfo.phone || ''
    form.email = userStore.userInfo.email || ''
    pwd.oldPassword = ''
    pwd.newPassword = ''
    pwd.confirm = ''
  }
})

async function saveProfile() {
  saving.value = true
  try {
    await updateProfile({
      nickname: form.nickname || undefined,
      phone: form.phone || undefined,
      email: form.email || undefined
    })
    // 同步 store（顶部昵称/头像即时生效）与本地缓存（刷新不丢）
    userStore.userInfo.nickname = form.nickname
    userStore.userInfo.phone = form.phone
    userStore.userInfo.email = form.email
    localStorage.setItem('ems_user', JSON.stringify(userStore.userInfo))
    ElMessage.success('个人信息已更新')
  } catch {
    // F-8 双弹清理：updateProfile 的失败提示由 axios 拦截器统一弹出
  } finally {
    saving.value = false
  }
}

async function savePassword() {
  if (!pwd.oldPassword) {
    ElMessage.warning('请填写原密码')
    return
  }
  if (!pwd.newPassword || pwd.newPassword.length < 6) {
    ElMessage.warning('新密码至少 6 位')
    return
  }
  if (pwd.newPassword !== pwd.confirm) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  changing.value = true
  try {
    await changePassword({ oldPassword: pwd.oldPassword, newPassword: pwd.newPassword })
    // 后端已清 password_changed 标记，同步 store 免得改密提醒继续挂
    userStore.userInfo.mustChangePassword = false
    ElMessage.success('密码已修改，下次登录请使用新密码')
    pwd.oldPassword = ''
    pwd.newPassword = ''
    pwd.confirm = ''
  } catch {
    // F-8 双弹清理：changePassword 的失败提示由 axios 拦截器统一弹出
  } finally {
    changing.value = false
  }
}
</script>
