<template>
  <PageContainer>
    <template #title>充电桩（OCPP 2.0.1）</template>
    <template #description>
      OCPP 充电桩接入管理：先建立设备并绑定桩编号，再签发设备密钥；远程命令经 WebSocket 下发，事务以 OCPP 事务表为准
    </template>
    <template #actions>
      <el-button type="primary" @click="openBindDrawer()">绑定充电桩</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadChargers" :default-page-size="20" empty-text="暂无已绑定的充电桩，请先绑定">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="按桩编号搜索"
          clearable
          style="width: 240px"
          @keyup.enter="tableRef?.refresh()"
          @clear="tableRef?.refresh()"
        />
      </template>
      <el-table-column prop="chargePointId" label="桩编号" min-width="150" />
      <el-table-column prop="sn" label="绑定设备 SN" min-width="160" />
      <el-table-column label="站点" min-width="100">
        <template #default="{ row }">{{ row.siteId ?? '未绑定站点' }}</template>
      </el-table-column>
      <el-table-column label="连接" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.online ? 'online' : 'offline'" />
        </template>
      </el-table-column>
      <el-table-column label="注册状态" width="110">
        <template #default="{ row }">
          <StatusTag :value="bootTag(row.bootStatus)" />
        </template>
      </el-table-column>
      <el-table-column prop="firmwareVersion" label="固件版本" min-width="120" />
      <el-table-column label="最近心跳" min-width="170">
        <template #default="{ row }">{{ fmtTime(row.heartbeatAt, true) }}</template>
      </el-table-column>
      <el-table-column prop="sessions" label="活跃会话" width="100" />
      <el-table-column label="操作" width="320" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openKeys(row)">密钥</el-button>
          <el-button link type="primary" @click="openCommand(row)">远程命令</el-button>
          <el-button link type="primary" @click="showDetail(row)">事务 / 回执</el-button>
          <el-button link type="danger" @click="onUnbind(row)">解绑</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <el-tabs v-model="detailTab" class="detail-tabs">
      <el-tab-pane label="事务记录" name="transactions">
        <div v-if="!current" class="detail-hint">点击列表行的「事务 / 回执」选择充电桩</div>
        <el-table v-else :data="transactions" size="small" border v-loading="detailLoading">
          <el-table-column prop="transactionId" label="事务号" min-width="150" />
          <el-table-column prop="connectorId" label="枪口" width="80" />
          <el-table-column prop="status" label="状态" width="110">
            <template #default="{ row }"><StatusTag :value="txTag(row.status)" /></template>
          </el-table-column>
          <el-table-column prop="energyKwh" label="电量 kWh" width="110" />
          <el-table-column prop="stopReason" label="停止原因" min-width="130" />
          <el-table-column label="开始" min-width="170">
            <template #default="{ row }">{{ fmtTime(row.startedAt, true) }}</template>
          </el-table-column>
          <el-table-column label="结束" min-width="170">
            <template #default="{ row }">{{ fmtTime(row.endedAt, true) }}</template>
          </el-table-column>
          <el-table-column label="入账会话" width="100">
            <template #default="{ row }">{{ row.chargeSessionId ?? '未入账' }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="幂等回执" name="receipts">
        <div v-if="!current" class="detail-hint">点击列表行的「事务 / 回执」选择充电桩</div>
        <el-table v-else :data="receipts" size="small" border v-loading="detailLoading">
          <el-table-column prop="messageId" label="MessageId" min-width="160" />
          <el-table-column prop="action" label="Action" min-width="160" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <StatusTag :value="row.completed ? 'completed' : 'pending'" />
            </template>
          </el-table-column>
          <el-table-column prop="responseDigest" label="响应摘要" min-width="180" />
          <el-table-column label="时间" min-width="170">
            <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 绑定抽屉 -->
    <FormDrawer
      v-model="bindVisible"
      title="绑定充电桩"
      :size="520"
      :loading="binding"
      @submit="onBind"
    >
      <el-form :model="bindForm" label-position="top">
        <el-form-item label="桩编号" required>
          <el-input v-model="bindForm.chargePointId" placeholder="如 CP-SIM-001" />
        </el-form-item>
        <el-form-item label="绑定设备" required>
          <el-select v-model="bindForm.deviceId" filterable placeholder="选择 protocol=ocpp 的设备" style="width: 100%">
            <el-option v-for="d in ocppDevices" :key="d.id" :label="`${d.sn || d.name}（#${d.id}）`" :value="d.id" />
          </el-select>
        </el-form-item>
        <div class="form-tip">桩编号在设备接入前预注册；设备协议须为 ocpp，且归属当前可见站点。</div>
      </el-form>
    </FormDrawer>

    <!-- 密钥管理 -->
    <el-dialog v-model="keysVisible" :title="`设备密钥 - ${current?.chargePointId ?? ''}`" width="760px" top="6vh">
      <div class="dialog-tip">明文密钥仅在签发或轮换成功时展示一次，关闭后无法再次查看，请立即交付设备侧。</div>
      <el-alert
        v-if="plainKey"
        type="warning"
        :closable="false"
        show-icon
        class="plain-key"
      >
        <template #title>新的设备密钥（仅本次可见）</template>
        <template #default>
          <code>{{ plainKey }}</code>
          <el-button link type="primary" @click="copyKey">复制</el-button>
        </template>
      </el-alert>
      <div class="dialog-actions">
        <el-button type="primary" :loading="keyBusy" @click="onIssueKey">签发新密钥</el-button>
      </div>
      <el-table :data="keys" size="small" border v-loading="keyBusy">
        <el-table-column prop="keySuffix" label="尾号" width="110" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <StatusTag :value="row.status === 'active' ? 'enabled' : 'disabled'" />
          </template>
        </el-table-column>
        <el-table-column label="最近使用" min-width="170">
          <template #default="{ row }">{{ fmtTime(row.lastUsedAt, true) }}</template>
        </el-table-column>
        <el-table-column label="签发时间" min-width="170">
          <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="160">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.status !== 'active'" @click="onRotateKey(row)">轮换</el-button>
            <el-button link type="danger" :disabled="row.status !== 'active'" @click="onRevokeKey(row)">吊销</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- 远程命令 -->
    <el-dialog v-model="commandVisible" :title="`远程命令 - ${current?.chargePointId ?? ''}`" width="680px" top="6vh">
      <el-form label-position="top">
        <el-form-item label="命令">
          <el-select v-model="command" style="width: 100%" @change="commandResult = null">
            <el-option label="远程启动（RequestStartTransaction）" value="start" />
            <el-option label="远程停止（RequestStopTransaction）" value="stop" />
            <el-option label="可用性变更（ChangeAvailability）" value="availability" />
            <el-option label="复位（Reset）" value="reset" />
            <el-option label="解锁枪口（UnlockConnector）" value="unlock" />
            <el-option label="触发上报（TriggerMessage）" value="trigger" />
            <el-option label="清除授权缓存（ClearCache）" value="clearCache" />
            <el-option label="读取变量（GetVariables）" value="getVariables" />
            <el-option label="设置变量（SetVariables）" value="setVariables" />
          </el-select>
        </el-form-item>

        <template v-if="command === 'start'">
          <el-form-item label="远程启动编号" required>
            <el-input-number v-model="commandForm.remoteStartId" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="EVSE 编号">
            <el-input-number v-model="commandForm.evseId" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="授权 IdToken">
            <el-input v-model="commandForm.idToken" />
          </el-form-item>
        </template>
        <el-form-item v-else-if="command === 'stop'" label="事务号" required>
          <el-input v-model="commandForm.transactionId" />
        </el-form-item>
        <template v-else-if="command === 'availability'">
          <el-form-item label="可用性" required>
            <el-select v-model="commandForm.operationalStatus" style="width: 100%">
              <el-option label="可用（Operative）" value="Operative" />
              <el-option label="停用（Inoperative）" value="Inoperative" />
            </el-select>
          </el-form-item>
          <el-form-item label="EVSE 编号">
            <el-input-number v-model="commandForm.evseId" :min="1" controls-position="right" />
          </el-form-item>
        </template>
        <el-form-item v-else-if="command === 'reset'" label="复位方式" required>
          <el-select v-model="commandForm.type" style="width: 100%">
            <el-option label="立即复位（Immediate）" value="Immediate" />
            <el-option label="空闲复位（OnIdle）" value="OnIdle" />
          </el-select>
        </el-form-item>
        <template v-else-if="command === 'unlock'">
          <el-form-item label="EVSE 编号">
            <el-input-number v-model="commandForm.evseId" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="枪口编号" required>
            <el-input-number v-model="commandForm.connectorId" :min="1" controls-position="right" />
          </el-form-item>
        </template>
        <el-form-item v-else-if="command === 'trigger'" label="触发消息" required>
          <el-select v-model="commandForm.requestedMessage" style="width: 100%">
            <el-option v-for="m in triggerOptions" :key="m" :label="m" :value="m" />
          </el-select>
        </el-form-item>
        <el-form-item v-else-if="command === 'getVariables' || command === 'setVariables'" label="变量定位（JSON 数组）">
          <el-input v-model="variablesJson" type="textarea" :rows="6" spellcheck="false" />
        </el-form-item>
        <div v-else class="form-tip">该命令不携带参数，下发后等待桩应答。</div>
      </el-form>

      <div v-if="commandResult" class="command-result">
        <div class="result-title">桩应答</div>
        <pre>{{ JSON.stringify(commandResult, null, 2) }}</pre>
      </div>
      <template #footer>
        <el-button @click="commandVisible = false">关闭</el-button>
        <el-button type="primary" :loading="commandBusy" @click="onRunCommand">下发命令</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { fmtTime } from '@/utils/format'
import { listDevices, type Device } from '@/api/device'
import {
  bindChargePoint,
  changeAvailability,
  clearCache,
  getVariables,
  issueKey,
  listChargePoints,
  listKeys,
  listReceipts,
  listTransactions,
  resetCharger,
  revokeKey,
  rotateKey,
  setVariables,
  startTransaction,
  stopTransaction,
  triggerMessage,
  unlockConnector,
  unbindChargePoint,
  type DeviceKeyRow,
  type OcppCharger,
  type OcppReceipt,
  type OcppResponse,
  type OcppTransaction,
  type OcppVariable
} from '@/api/ocpp'

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const current = ref<OcppCharger | null>(null)

async function loadChargers(params: { page: number; size: number }) {
  return await listChargePoints({ ...params, keyword: keyword.value || undefined })
}

function bootTag(status: string): string {
  if (status === 'Accepted') return 'enabled'
  if (status === 'Rejected') return 'failed'
  return 'pending'
}

function txTag(status: string): string {
  if (status === 'Ended') return 'completed'
  if (status === 'Started') return 'charging'
  return 'pending'
}

// ---- 绑定 ----
const bindVisible = ref(false)
const binding = ref(false)
const bindForm = ref({ chargePointId: '', deviceId: undefined as number | undefined })
const ocppDevices = ref<Device[]>([])

onMounted(async () => {
  try {
    const res = await listDevices()
    const all = Array.isArray(res) ? res : (res.records ?? res.list ?? [])
    ocppDevices.value = all.filter((d) => d.protocol === 'ocpp')
  } catch {
    // 设备列表拉取失败时下拉为空，request 层已提示
  }
})

function openBindDrawer() {
  bindForm.value = { chargePointId: '', deviceId: undefined }
  bindVisible.value = true
}

async function onBind() {
  const form = bindForm.value
  if (!form.chargePointId.trim() || !form.deviceId) {
    ElMessage.warning('请填写桩编号并选择绑定设备')
    return
  }
  binding.value = true
  try {
    await bindChargePoint({ chargePointId: form.chargePointId.trim(), deviceId: form.deviceId })
    ElMessage.success('绑定成功，设备可使用该桩编号发起握手')
    bindVisible.value = false
    tableRef.value?.refresh()
  } finally {
    binding.value = false
  }
}

async function onUnbind(row: OcppCharger) {
  try {
    await ElMessageBox.confirm(
      `确认解绑「${row.chargePointId}」？解绑后设备再次握手将被拒绝，已产生的充电事务不受影响。`,
      '解绑确认',
      { type: 'warning', confirmButtonText: '确认解绑' }
    )
  } catch {
    return
  }
  await unbindChargePoint(row.chargePointId)
  ElMessage.success('已解绑')
  if (current.value?.chargePointId === row.chargePointId) current.value = null
  tableRef.value?.refresh()
}

// ---- 事务 / 回执 ----
const detailTab = ref('transactions')
const detailLoading = ref(false)
const transactions = ref<OcppTransaction[]>([])
const receipts = ref<OcppReceipt[]>([])

async function showDetail(row: OcppCharger) {
  current.value = row
  detailLoading.value = true
  try {
    ;[transactions.value, receipts.value] = await Promise.all([
      listTransactions(row.chargePointId),
      listReceipts(row.chargePointId)
    ])
  } finally {
    detailLoading.value = false
  }
}

// ---- 密钥 ----
const keysVisible = ref(false)
const keyBusy = ref(false)
const keys = ref<DeviceKeyRow[]>([])
const plainKey = ref('')

async function openKeys(row: OcppCharger) {
  current.value = row
  plainKey.value = ''
  keysVisible.value = true
  await reloadKeys()
}

async function reloadKeys() {
  if (!current.value) return
  keyBusy.value = true
  try {
    keys.value = (await listKeys(current.value.chargePointId)) || []
  } finally {
    keyBusy.value = false
  }
}

async function onIssueKey() {
  if (!current.value) return
  try {
    await ElMessageBox.confirm(
      '签发后旧密钥仍然有效；新明文只展示这一次，请确认可立即交付设备侧。',
      '签发密钥',
      { type: 'warning', confirmButtonText: '确认签发' }
    )
  } catch {
    return
  }
  keyBusy.value = true
  try {
    const res = await issueKey(current.value.chargePointId)
    plainKey.value = res.key
    await reloadKeys()
    ElMessage.success('密钥已签发，请立即复制保存')
  } finally {
    keyBusy.value = false
  }
}

async function onRotateKey(row: DeviceKeyRow) {
  try {
    await ElMessageBox.confirm(
      `轮换尾号 ${row.keySuffix} 的密钥？旧密钥立即失效，请同步更新设备侧配置。`,
      '轮换确认',
      { type: 'warning', confirmButtonText: '确认轮换' }
    )
  } catch {
    return
  }
  keyBusy.value = true
  try {
    const res = await rotateKey(row.id)
    plainKey.value = res.key
    await reloadKeys()
    ElMessage.success('密钥已轮换，新明文请立即保存')
  } finally {
    keyBusy.value = false
  }
}

async function onRevokeKey(row: DeviceKeyRow) {
  try {
    await ElMessageBox.confirm(
      `吊销尾号 ${row.keySuffix} 的密钥？使用该密钥的连接与上报将立即被拒绝。`,
      '吊销确认',
      { type: 'warning', confirmButtonText: '确认吊销' }
    )
  } catch {
    return
  }
  await revokeKey(row.id)
  ElMessage.success('密钥已吊销')
  await reloadKeys()
}

async function copyKey() {
  try {
    await navigator.clipboard.writeText(plainKey.value)
    ElMessage.success('已复制到剪贴板')
  } catch {
    ElMessage.warning('浏览器未授权剪贴板，请手动选中复制')
  }
}

// ---- 远程命令 ----
const triggerOptions = ['BootNotification', 'Heartbeat', 'StatusNotification', 'MeterValues']
const highRiskCommands = new Set(['reset', 'unlock', 'clearCache'])

const commandVisible = ref(false)
const commandBusy = ref(false)
const command = ref('start')
const commandResult = ref<OcppResponse | null>(null)
const commandForm = ref({
  remoteStartId: 1,
  evseId: 1,
  idToken: '',
  transactionId: '',
  operationalStatus: 'Operative',
  type: 'Immediate' as 'Immediate' | 'OnIdle',
  connectorId: 1,
  requestedMessage: 'BootNotification'
})
const variablesJson = ref(
  '[{"component":{"name":"OCPPCommCtrlr"},"variable":{"name":"HeartbeatInterval"},"attributeValue":"60"}]'
)

function openCommand(row: OcppCharger) {
  current.value = row
  command.value = 'start'
  commandResult.value = null
  commandVisible.value = true
}

function parseVariables(): OcppVariable[] | null {
  try {
    const parsed: unknown = JSON.parse(variablesJson.value)
    if (!Array.isArray(parsed)) {
      ElMessage.warning('变量配置必须是 JSON 数组')
      return null
    }
    return parsed as OcppVariable[]
  } catch {
    ElMessage.warning('变量配置不是合法 JSON')
    return null
  }
}

async function onRunCommand() {
  if (!current.value) return
  const cpId = current.value.chargePointId
  const f = commandForm.value
  if (highRiskCommands.has(command.value)) {
    const label: Record<string, string> = {
      reset: '复位充电桩',
      unlock: '解锁枪口',
      clearCache: '清除桩端授权缓存'
    }
    try {
      await ElMessageBox.confirm(
        `确认对「${cpId}」执行${label[command.value]}？该操作会影响正在充电的车辆，请确认现场安全。`,
        '高危操作确认',
        { type: 'warning', confirmButtonText: '确认下发', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }
  commandBusy.value = true
  commandResult.value = null
  try {
    switch (command.value) {
      case 'start':
        if (!f.idToken.trim()) {
          ElMessage.warning('请填写授权 IdToken')
          return
        }
        commandResult.value = await startTransaction(cpId, {
          remoteStartId: f.remoteStartId,
          evseId: f.evseId,
          idToken: f.idToken.trim()
        })
        break
      case 'stop':
        if (!f.transactionId.trim()) {
          ElMessage.warning('请填写事务号')
          return
        }
        commandResult.value = await stopTransaction(cpId, f.transactionId.trim())
        break
      case 'availability':
        commandResult.value = await changeAvailability(cpId, {
          operationalStatus: f.operationalStatus,
          evseId: f.evseId
        })
        break
      case 'reset':
        commandResult.value = await resetCharger(cpId, f.type)
        break
      case 'unlock':
        commandResult.value = await unlockConnector(cpId, f.connectorId, f.evseId)
        break
      case 'trigger':
        commandResult.value = await triggerMessage(cpId, f.requestedMessage)
        break
      case 'clearCache':
        commandResult.value = await clearCache(cpId)
        break
      case 'getVariables': {
        const variables = parseVariables()
        if (!variables) return
        commandResult.value = await getVariables(cpId, variables)
        break
      }
      case 'setVariables': {
        const variables = parseVariables()
        if (!variables) return
        commandResult.value = await setVariables(cpId, variables)
        break
      }
    }
    ElMessage.success('命令执行成功')
  } finally {
    commandBusy.value = false
  }
}
</script>

<style scoped>
.detail-tabs {
  margin-top: 18px;
}
.detail-hint {
  padding: 24px 0;
  color: var(--text-secondary);
  font-size: 13px;
}
.form-tip {
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.6;
}
.dialog-tip {
  margin-bottom: 12px;
  color: var(--text-secondary);
  font-size: 13px;
}
.dialog-actions {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 10px;
}
.plain-key {
  margin-bottom: 14px;
}
.plain-key code {
  font-family: monospace;
  word-break: break-all;
  margin-right: 8px;
}
.command-result {
  margin-top: 12px;
}
.result-title {
  margin-bottom: 6px;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
}
.command-result pre {
  max-height: 240px;
  overflow: auto;
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: var(--bg-subtle, #f5f7fa);
  font-size: 12px;
  line-height: 1.5;
}
</style>
