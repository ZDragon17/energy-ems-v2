<template>
  <PageContainer>
    <template #title>白标设置</template>
    <template #description>系统名称、Logo 与登录页品牌定制（图片均为外链 URL）</template>

    <div class="wl-card">
      <el-form :model="form" label-width="120px" style="max-width: 560px">
        <el-form-item label="系统名称" required>
          <el-input v-model="form.systemName" placeholder="如 XX 能源管理平台" />
        </el-form-item>
        <el-form-item label="Logo URL">
          <el-input v-model="form.logoUrl" placeholder="https://..." />
          <div v-if="form.logoUrl" class="img-preview">
            <span>预览：</span>
            <el-image :src="form.logoUrl" fit="contain" style="height: 40px" />
          </div>
        </el-form-item>
        <el-form-item label="登录背景 URL">
          <el-input v-model="form.loginBgUrl" placeholder="https://..." />
          <div v-if="form.loginBgUrl" class="img-preview">
            <span>预览：</span>
            <el-image :src="form.loginBgUrl" fit="cover" style="width: 200px; height: 60px" />
          </div>
        </el-form-item>
        <el-form-item label="站点图标 URL">
          <el-input v-model="form.faviconUrl" placeholder="https://...（浏览器标签页图标）" />
          <div v-if="form.faviconUrl" class="img-preview">
            <span>预览：</span>
            <el-image :src="form.faviconUrl" fit="contain" style="height: 24px" />
          </div>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="onSave">保存</el-button>
        </el-form-item>
      </el-form>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import { getWhiteLabel, updateWhiteLabel, type WhiteLabelConfig } from '@/api/whiteLabel'
import { useAppStore } from '@/stores/app'

const appStore = useAppStore()
const saving = ref(false)
const form = reactive<WhiteLabelConfig>({ systemName: '', logoUrl: '', loginBgUrl: '', faviconUrl: '' })

onMounted(async () => {
  const data = await getWhiteLabel().catch(() => null)
  if (data) Object.assign(form, data)
})

async function onSave() {
  if (!form.systemName) {
    ElMessage.warning('系统名称不能为空')
    return
  }
  saving.value = true
  try {
    await updateWhiteLabel({ ...form })
    ElMessage.success('保存成功')
    // 登录页经 /white-label/public 读取，主框架品牌立即刷新
    appStore.loadWhiteLabel()
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.wl-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  padding: 24px;
}
.img-preview {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  color: var(--text-secondary);
  font-size: 12px;
}
</style>
