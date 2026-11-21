<template>
  <el-dialog v-model="visible" title="告警通知渠道" width="820px" append-to-body @open="load">
    <p class="hint">
      告警触发后，除系统内弹窗外，按下面的渠道推送到站外（自有 Webhook、企业微信/钉钉/飞书机器人或邮件）。
      每个渠道可设最低推送级别；通知失败不影响告警本身。机器人地址与密钥一律不回显，编辑时留空即保留原值。
    </p>

    <el-table :data="rows" v-loading="loading" size="small" empty-text="尚未配置通知渠道，告警只在系统内展示">
      <el-table-column prop="name" label="名称" min-width="110" show-overflow-tooltip />
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ TYPE_TEXT[row.type] || row.type }}</template>
      </el-table-column>
      <el-table-column prop="url" label="地址 / 收件人" min-width="180" show-overflow-tooltip />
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

    <el-form v-if="formVisible" :model="form" label-width="110px" class="channel-form">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" maxlength="64" placeholder="如 运维值班群" />
      </el-form-item>
      <el-form-item label="渠道类型" required>
        <el-select v-model="form.type" :disabled="!!editingId" style="width: 220px" @change="onTypeChange">
          <el-option v-for="t in TYPES" :key="t.value" :label="t.label" :value="t.value" />
        </el-select>
        <div v-if="editingId" class="tip">编辑时类型只读；需变更目标请新建渠道，旧凭据不会被带到新目标。</div>
      </el-form-item>
      <el-form-item :label="form.type === 'email' ? '收件人' : '地址'" required>
        <el-input v-if="form.type === 'email'" v-model="recipientsText" type="textarea" :rows="2"
          placeholder="每行一个邮箱地址，如 ops@example.com" />
        <el-input v-else v-model="form.url" :placeholder="editingId ? '留空保留现有地址；输入新地址则覆盖' : urlPlaceholder" />
        <div class="tip">
          {{ form.type === 'email'
            ? '测试仅调用当前已接线的发送器；若 SMTP 未接线，通知只落服务端日志，不会送达收件人。'
            : '仅支持公网 http(s)；机器人地址本身含密钥，保存后不再回显。' }}
        </div>
      </el-form-item>
      <el-form-item label="密钥">
        <el-input v-model="form.secret" type="password" show-password
          :placeholder="editingId ? '留空保持原密钥' : (form.type === 'webhook' ? '可选，随请求头 X-Webhook-Secret 发送' : '可选，机器人/签名密钥')" />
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
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createAlertChannel,
  deleteAlertChannel,
  listAlertChannels,
  testAlertChannel,
  updateAlertChannel,
  type AlertChannel,
  type AlertChannelSave,
  type AlertChannelType
} from '@/api/alertChannel'

const visible = defineModel<boolean>({ default: false })

const TYPES: { value: AlertChannelType; label: string }[] = [
  { value: 'webhook', label: 'Webhook（自有网关）' },
  { value: 'wechat_work', label: '企业微信机器人' },
  { value: 'dingtalk', label: '钉钉机器人' },
  { value: 'feishu', label: '飞书机器人' },
  { value: 'email', label: '邮件' }
]
const TYPE_TEXT: Record<string, string> = Object.fromEntries(TYPES.map((t) => [t.value, t.label]))
const LEVEL_TEXT: Record<string, string> = { info: '全部', important: '重要+', urgent: '仅紧急' }

const rows = ref<AlertChannel[]>([])
const loading = ref(false)
const testingId = ref<number | null>(null)
const formVisible = ref(false)
const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive<AlertChannelSave>({
  name: '', type: 'webhook', url: '', config: '{}', secret: '', minLevel: 'important', enabled: 1
})
/** 邮件收件人用文本域编辑，保存时序列化为 JSON 放进 config */
const recipientsText = ref('')

const urlPlaceholder = computed(() => {
  switch (form.type) {
    case 'wechat_work': return 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=...'
    case 'dingtalk': return 'https://oapi.dingtalk.com/robot/send?access_token=...'
    case 'feishu': return 'https://open.feishu.cn/open-apis/bot/v2/hook/...'
    default: return 'https://...'
  }
})

async function load() {
  loading.value = true
  try {
    rows.value = (await listAlertChannels()) ?? []
  } catch {
    // 列表拉取失败留在空态提示，不产生未处理的 Promise 拒绝（@open 事件处理器内）
    ElMessage.error('通知渠道列表加载失败，请重试')
  } finally {
    loading.value = false
  }
}

function openForm(row?: AlertChannel) {
  editingId.value = row?.id ?? null
  const config = row?.config ?? '{}'
  let recipients = ''
  if (row?.type === 'email') {
    try {
      const parsed = JSON.parse(config) as { recipients?: string[] }
      recipients = (parsed.recipients ?? []).join('\n')
    } catch {
      recipients = ''
    }
  }
  // 机器人地址回显 masked 文案（含凭据，不回显），同类型编辑留空/占位文案均保留真实地址
  Object.assign(form, row
    ? { name: row.name, type: row.type, url: row.url, config, secret: '', minLevel: row.minLevel, enabled: row.enabled }
    : { name: '', type: 'webhook', url: '', config: '{}', secret: '', minLevel: 'important', enabled: 1 })
  recipientsText.value = recipients
  formVisible.value = true
}

function onTypeChange() {
  // 类型只读编辑，此函数只服务新建：切换类型清空旧目标，绝不携带上一类型的地址/密钥
  form.url = ''
  form.secret = ''
  recipientsText.value = ''
  form.config = '{}'
}

function buildConfig(): string | undefined {
  if (form.type !== 'email') return undefined
  // 邮件配置在表单中仅编辑收件人，服务端要求至少一个有效地址。
  const recipients = recipientsText.value.split(/[\n,;]/).map((s) => s.trim()).filter(Boolean)
  return JSON.stringify({ recipients })
}

async function onSave() {
  if (!form.name.trim()) {
    ElMessage.warning('名称必填')
    return
  }
  if (form.type === 'email') {
    if (!recipientsText.value.trim()) {
      ElMessage.warning('请填写至少一个收件人')
      return
    }
  } else if (editingId.value && (!form.url.trim() || form.url.trim() === '已配置（含凭据，不回显）')) {
    // 同类型编辑：留空或 masked 占位文案原样提交 = 保留服务端现有地址，后端不会覆盖
  } else if (!form.url.trim()) {
    ElMessage.warning('地址必填')
    return
  }
  const payload: AlertChannelSave = { ...form, config: buildConfig() ?? form.config }
  saving.value = true
  try {
    if (editingId.value) await updateAlertChannel(editingId.value, payload)
    else await createAlertChannel(payload)
    ElMessage.success('已保存')
    formVisible.value = false
    await load()
  } catch (e) {
    // 400/409 等预期业务错误与网络失败都收敛为提示，不产生未处理的 Promise 拒绝
    ElMessage.error(e instanceof Error && e.message ? e.message : '保存失败，请重试')
  } finally {
    saving.value = false
  }
}

async function onTest(row: AlertChannel) {
  testingId.value = row.id
  try {
    const r = await testAlertChannel(row.id)
    if (r.ok) {
      // 邮件落日志发送器返回 ok=true，但并未送达收件人，不可谎称「已送达」
      const note = row.type === 'email' && r.message?.includes('落日志')
        ? `（当前仅落日志，${r.message}）` : (r.message ? `（${r.message}）` : '')
      ElMessage.success(`测试调用成功${r.status ? ` HTTP ${r.status}` : ''}${note}`)
    } else {
      ElMessage.error(`测试失败：${r.message}`)
    }
  } catch (e) {
    // 404/409 等预期错误与网络失败收敛为提示，不产生未处理的 Promise 拒绝
    ElMessage.error(e instanceof Error && e.message ? e.message : '测试调用失败，请重试')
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
  try {
    await deleteAlertChannel(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    // 删除失败的预期错误（404 等）收敛为提示，不产生未处理的 Promise 拒绝
    ElMessage.error(e instanceof Error && e.message ? e.message : '删除失败，请重试')
  }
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
