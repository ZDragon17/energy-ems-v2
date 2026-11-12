<template>
  <el-dialog v-model="visible" title="告警通知渠道" width="760px" append-to-body @open="load">
    <p class="hint">
      告警触发后，除系统内弹窗外，按下面的渠道推送到站外（企业微信 / 钉钉 / 飞书机器人或自有网关，POST JSON）。
      每个渠道可设最低推送级别；通知失败不影响告警本身。
    </p>

    <el-table :data="rows" v-loading="loading" size="small" empty-text="尚未配置通知渠道，告警只在系统内展示">
      <el-table-column prop="name" label="名称" min-width="110" show-overflow-tooltip />
      <el-table-column prop="url" label="地址" min-width="200" show-overflow-tooltip />
      <el-table-column label="级别" width="90">
        <template #default="{ row }">{{ LEVEL_TEXT[row.minLevel] }}</template>
      </el-table-column>
      <el-table-column label="状态" width="70">
        <template #default="{ row }">
          <el-tag :type="row.enabled === 1 ? 'success' : 'info'" size="small" disable-transitions>
            {{ row.enabled === 1 ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="170">
        <template #default="{ row }">
          <el-button size="small" link type="primary" :loading="testingId === row.id" @click="onTest(row)">测试</el-button>
          <el-button size="small" link type="primary" @click="openForm(row)">编辑</el-button>
          <el-button size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="add-row">
      <el-button type="primary" size="small" @click="openForm()">新增渠道</el-button>
    </div>

    <el-form v-if="formVisible" :model="form" label-width="90px" class="channel-form">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" maxlength="64" placeholder="如 运维值班群" />
      </el-form-item>
      <el-form-item label="Webhook" required>
        <el-input v-model="form.url" placeholder="https://..." />
        <div class="tip">仅支持公网 http(s) 地址；内网/本机地址出于安全原因会被拒绝</div>
      </el-form-item>
      <el-form-item label="密钥">
        <el-input v-model="form.secret" type="password" show-password :placeholder="editingId ? '留空保持原密钥' : '可选，随请求头 X-Webhook-Secret 发送'" />
      </el-form-item>
      <el-form-item label="最低级别">
        <el-radio-group v-model="form.minLevel">
          <el-radio value="info">全部</el-radio>
          <el-radio value="important">重要及以上</el-radio>
          <el-radio value="urgent">仅紧急</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="启用">
        <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="saving" @click="onSave">保存</el-button>
        <el-button @click="formVisible = false">取消</el-button>
      </el-form-item>
    </el-form>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createAlertChannel,
  deleteAlertChannel,
  listAlertChannels,
  testAlertChannel,
  updateAlertChannel,
  type AlertChannel,
  type AlertChannelSave
} from '@/api/alertChannel'

const visible = defineModel<boolean>({ default: false })

const LEVEL_TEXT: Record<string, string> = { info: '全部', important: '重要+', urgent: '仅紧急' }

const rows = ref<AlertChannel[]>([])
const loading = ref(false)
const testingId = ref<number | null>(null)
const formVisible = ref(false)
const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive<AlertChannelSave>({ name: '', url: '', secret: '', minLevel: 'important', enabled: 1 })

async function load() {
  loading.value = true
  try {
    rows.value = (await listAlertChannels()) ?? []
  } finally {
    loading.value = false
  }
}

function openForm(row?: AlertChannel) {
  editingId.value = row?.id ?? null
  Object.assign(form, row
    ? { name: row.name, url: row.url, secret: '', minLevel: row.minLevel, enabled: row.enabled }
    : { name: '', url: '', secret: '', minLevel: 'important', enabled: 1 })
  formVisible.value = true
}

async function onSave() {
  if (!form.name.trim() || !form.url.trim()) {
    ElMessage.warning('名称与 Webhook 地址必填')
    return
  }
  saving.value = true
  try {
    if (editingId.value) await updateAlertChannel(editingId.value, { ...form })
    else await createAlertChannel({ ...form })
    ElMessage.success('已保存')
    formVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

async function onTest(row: AlertChannel) {
  testingId.value = row.id
  try {
    const r = await testAlertChannel(row.id)
    if (r.ok) ElMessage.success(`测试通知已送达（HTTP ${r.status}）`)
    else ElMessage.error(`测试失败：${r.message}`)
  } finally {
    testingId.value = null
  }
}

async function onDelete(row: AlertChannel) {
  try {
    await ElMessageBox.confirm(`删除通知渠道「${row.name}」？`, '删除确认', { type: 'warning' })
  } catch {
    return
  }
  await deleteAlertChannel(row.id)
  ElMessage.success('已删除')
  await load()
}
</script>

<style scoped>
.hint {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.7;
}
.add-row {
  margin: 12px 0;
}
.channel-form {
  padding-top: 12px;
  border-top: 1px dashed var(--border-base);
}
.tip {
  font-size: 12px;
  color: var(--text-muted);
  margin-top: 4px;
}
</style>
