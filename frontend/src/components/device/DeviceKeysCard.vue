<template>
  <div class="dd-card">
    <div class="dd-card-title">
      接入密钥（API-Key）
      <span class="head-actions">
        <el-button size="small" link type="primary" @click="reload">刷新</el-button>
        <el-button v-if="isAdmin" size="small" link type="primary" :loading="issuing" @click="onIssue">
          签发新密钥
        </el-button>
      </span>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="密钥落库为哈希：明文只在签发/轮换时展示一次，请当场复制保存"
      style="margin-bottom: 12px"
    />

    <!-- 签发/轮换返回的一次性明文：关掉即无法再取 -->
    <el-alert v-if="plainKey" type="warning" :closable="true" show-icon @close="plainKey = ''">
      <template #title>
        <span class="plain-wrap">
          新密钥明文（仅此一次）：<code class="plain-key">{{ plainKey }}</code>
          <el-button size="small" type="primary" link @click="copyPlain">复制</el-button>
        </span>
      </template>
    </el-alert>

    <el-table v-loading="loading" :data="keys" size="small" border max-height="280">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="密钥" width="130">
        <template #default="{ row }">…{{ row.keySuffix || '****' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 'active' ? 'success' : 'info'" size="small" disable-transitions>
            {{ row.status === 'active' ? '生效中' : '已吊销' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="最近使用" width="160">
        <template #default="{ row }">{{ fmtTime(row.lastUsedAt, true) }}</template>
      </el-table-column>
      <el-table-column label="创建时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
      </el-table-column>
      <el-table-column v-if="isAdmin" label="操作" width="140" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'active'"
            size="small"
            link
            type="primary"
            @click="onRotate(row)"
          >轮换</el-button>
          <el-button
            v-if="row.status === 'active'"
            size="small"
            link
            type="danger"
            @click="onRevoke(row)"
          >吊销</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty :image-size="60" description="该设备尚未签发密钥" />
      </template>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { fmtTime } from '@/utils/format'
import { listDeviceKeys, issueDeviceKey, revokeDeviceKey, rotateDeviceKey, type DeviceApiKeyRow } from '@/api/deviceAuth'
import { useUserStore } from '@/stores/user'

const props = defineProps<{ deviceId: string | number; deviceName?: string }>()

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const loading = ref(false)
const issuing = ref(false)
const keys = ref<DeviceApiKeyRow[]>([])
const plainKey = ref('')

async function reload() {
  loading.value = true
  try {
    keys.value = (await listDeviceKeys(props.deviceId)) ?? []
  } catch {
    // 设备不存在（404）：就地空态，不产生 unhandled rejection 噪音（R98）
    keys.value = []
  } finally {
    loading.value = false
  }
}

onMounted(reload)

// deviceId 变化时自动刷新（路由复用场景）
watch(() => props.deviceId, () => void reload())

async function onIssue() {
  await ElMessageBox.confirm(
    `为设备「${props.deviceName ?? props.deviceId}」签发新密钥？明文仅展示一次。`,
    '签发确认',
    { type: 'info' }
  )
  issuing.value = true
  try {
    const res = await issueDeviceKey(props.deviceId)
    plainKey.value = res.key
    await reload()
  } finally {
    issuing.value = false
  }
}

async function onRotate(row: DeviceApiKeyRow) {
  await ElMessageBox.confirm(
    `轮换后旧密钥（…${row.keySuffix || '****'}）立即失效，设备需更新为新密钥才能继续上报。是否继续？`,
    '轮换确认',
    { type: 'warning' }
  )
  const res = await rotateDeviceKey(row.id)
  plainKey.value = res.key
  await reload()
}

async function onRevoke(row: DeviceApiKeyRow) {
  await ElMessageBox.confirm(
    `吊销后密钥（…${row.keySuffix || '****'}）立即失效，且不可恢复。是否继续？`,
    '吊销确认',
    { type: 'warning' }
  )
  await revokeDeviceKey(row.id)
  ElMessage.success('密钥已吊销')
  await reload()
}

async function copyPlain() {
  try {
    await navigator.clipboard.writeText(plainKey.value)
    ElMessage.success('已复制到剪贴板')
  } catch {
    // 剪贴板 API 不可用（非 https/权限拒绝）时退化提示手动选择
    ElMessage.warning('复制失败，请手动选中复制')
  }
}
</script>

<style scoped>
.dd-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px;
}
.dd-card-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 12px;
}
.head-actions {
  display: inline-flex;
  gap: 4px;
}
.plain-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.plain-key {
  font-family: monospace;
  padding: 2px 6px;
  background: var(--bg-hover, rgba(0, 0, 0, 0.06));
  border-radius: 4px;
  user-select: all;
}
</style>
