<template>
  <PageContainer>
    <template #title>告警中心</template>
    <template #description>设备告警的确认与恢复处理</template>

    <ProTable ref="tableRef" :loader="loadAlerts" @selection-change="(rows: unknown[]) => (selected = rows as Array<{ id: number; status: string }>)">
      <template #search>
        <div v-if="selected.length && canOperate" class="batch-bar">
          <span class="batch-count">已选 {{ selected.length }} 条（仅活动/已确认可恢复）</span>
          <el-button size="small" type="success" plain :loading="batchLoading" @click="onBatchRecover">批量恢复</el-button>
          <el-button v-if="userStore.modules.includes('workorder')" size="small" type="warning" plain @click="onBatchTransfer">批量转工单</el-button>
        </div>
        <el-select v-if="isSuperAdmin" v-model="tenantId" placeholder="全部租户" clearable filterable
          style="width: 160px" @change="refresh">
          <el-option v-for="t in tenants" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
        <el-select v-model="siteFilter" filterable clearable placeholder="全部站点" style="width: 180px" @change="refresh">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-select v-model="level" placeholder="全部级别" clearable style="width: 140px" @change="refresh">
          <el-option label="紧急" value="urgent" />
          <el-option label="重要" value="important" />
          <el-option label="提示" value="info" />
        </el-select>
        <el-select v-model="status" placeholder="全部状态" clearable style="width: 140px" @change="refresh">
          <el-option label="活动" value="active" />
          <el-option label="已确认" value="ack" />
          <el-option label="已恢复" value="recovered" />
        </el-select>
        <!-- 导出与列表同筛选口径（级别/状态），单次上限 5000 行 -->
        <el-button :loading="exporting" @click="onExport">导出</el-button>
      </template>

      <el-table-column type="selection" width="42" :selectable="selectableRow" />
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="message" label="告警内容" min-width="260" show-overflow-tooltip />
      <el-table-column label="设备" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button v-if="row.deviceId" link type="primary" @click="openDevice(row.deviceId)">{{ deviceName(row.deviceId) }}</el-button>
          <span v-else>--</span>
        </template>
      </el-table-column>
      <el-table-column label="站点" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button v-if="row.siteId" link type="primary" @click="openSite(row.siteId)">{{ siteName(row.siteId) }}</el-button>
          <span v-else>--</span>
        </template>
      </el-table-column>
      <el-table-column label="级别" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.level" />
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="发生时间" width="150">
        <template #default="{ row }">{{ fmtTime(row.occurTime, true) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="220" fixed="right">
        <template #default="{ row }">
          <!-- ack/recover 后端为 SUPER_ADMIN|admin 角色门：普通用户隐藏（点了必 403）。
               超管下钻他租户时隐藏操作（ack/recover 按会话租户 404 隔离——下钻=只读观察） -->
          <template v-if="canOperate">
            <el-button size="small" type="primary" plain :disabled="row.status !== 'active'"
              @click="onAck(row)">
              确认
            </el-button>
            <el-button size="small" type="success" plain :disabled="row.status === 'recovered'"
              @click="onRecover(row)">
              恢复
            </el-button>
            <el-button v-if="userStore.modules.includes('workorder')" size="small" text type="warning"
              @click="onTransfer(row)">
              转工单
            </el-button>
          </template>
        </template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtTime } from '@/utils/format'
import { listAlerts, ackAlert, recoverAlert, batchRecoverAlerts, exportAlertRecords } from '@/api/alert'
import { createFromAlert } from '@/api/workorder'
import { useRouter } from 'vue-router'
import { listDevices } from '@/api/device'
import { subscribeRealtime } from '@/api/realtime'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

/**
 * A2 硬伤修复：绑定后端真实字段 message/occurTime/deviceId
 * （旧页绑 title/deviceName/createdAt 三列全空）；ack 状态显示"已确认"非"已恢复"。
 * 设备名由 devices 列表本地映射（deviceId → name），拉取失败降级显示 #id。
 */
const tableRef = ref<InstanceType<typeof ProTable>>()
/** 多选批量恢复（R47）：选中行快照（type="selection" 列由下方声明） */
const selected = ref<Array<{ id: number; status: string }>>([])
const level = ref('')
const status = ref('')

const exporting = ref(false)
/** 导出告警记录：与列表同筛选（级别/状态），blob 下载按当前日期命名 */
async function onExport() {
  exporting.value = true
  try {
    const blob = (await exportAlertRecords({
      level: level.value || undefined,
      status: status.value || undefined
    })) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `告警记录-${new Date().toISOString().slice(0, 10)}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}

/** 超管租户下钻（后端 /api/alert/records 支持 tenantId 参数；列表默认按会话租户过滤） */
import { useRoute } from 'vue-router'
import { listSites, type Site } from '@/api/site'
const isSuperAdmin = userStore.isSuperAdmin
const tenantId = ref<number | undefined>()
const tenants = ref<{ id: number; name: string }[]>([])
const route = useRoute()
const siteFilter = ref<number | undefined>(route.query.siteId ? Number(route.query.siteId) : undefined)
const sites = ref<Site[]>([])
listSites({ pageNum: 1, pageSize: 500 })
  .then((res) => { sites.value = res.records ?? res.list ?? [] })
  .catch(() => { sites.value = [] })
function siteName(id: number) { return sites.value.find((s) => s.id === id)?.name ?? `站点 #${id}` }
function openSite(id: number) { void router.push(`/sites/${id}`) }
function openDevice(id: number) { void router.push(`/devices/${id}`) }
if (isSuperAdmin) {
  // 静默拉取租户清单（失败仅无下钻能力，不影响本租户视图）
  import('@/api/tenant').then(({ getTenants }) => getTenants())
    .then((rows) => { tenants.value = rows as { id: number; name: string }[] })
    .catch(() => { /* 保持空选项 */ })
}

/** ack/recover/转工单 = SUPER_ADMIN|admin 角色门（后端 @SaCheckRole OR），普通用户隐藏 */
const canManage = isSuperAdmin || (userStore.userInfo.rawRoles ?? []).includes('admin')
/** 超管下钻他租户 = 只读观察：ack/recover API 按会话租户 404 隔离（安全设计），操作按钮隐藏 */
const canOperate = computed(() => canManage && !(isSuperAdmin && !!tenantId.value))

const deviceNames = ref<Record<number, string>>({})
listDevices()
  .then((res) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: { id: number; name: string }[] }).records) ?? []
    const map: Record<number, string> = {}
    for (const d of rows as { id: number; name: string }[]) map[d.id] = d.name
    deviceNames.value = map
  })
  .catch(() => { /* 降级显示 #id */ })

function deviceName(deviceId?: number): string {
  if (deviceId == null) return '--'
  return deviceNames.value[deviceId] ?? `设备 #${deviceId}`
}

async function loadAlerts(params: { page: number; size: number }) {
  const res = await listAlerts({
    page: params.page,
    pageSize: params.size,
    level: level.value || undefined,
    status: status.value || undefined,
    siteId: siteFilter.value || undefined,
    ...(isSuperAdmin && tenantId.value ? { tenantId: tenantId.value } : {})
  })
  return res as { records?: unknown[]; list?: unknown[]; total?: number }
}

function refresh() {
  tableRef.value?.refresh()
}

async function onAck(row: { id: number }) {
  await ackAlert(row.id)
  ElMessage.success('已确认')
  tableRef.value?.reload()
}

async function onRecover(row: { id: number }) {
  await recoverAlert(row.id)
  ElMessage.success('已恢复')
  tableRef.value?.reload()
}

/** 已恢复行不可选（批量恢复无意义） */
function selectableRow(row: { status: string }) {
  return row.status !== 'recovered'
}


const batchLoading = ref(false)
/** 批量恢复（R47）：只提交 active/ack 行；后端逐条幂等跳过失败行 */
async function onBatchRecover() {
  const ids = selected.value.filter((r) => r.status !== 'recovered').map((r) => r.id)
  if (!ids.length) {
    ElMessage.warning('所选行中没有可恢复的告警')
    return
  }
  await ElMessageBox.confirm(`确认批量恢复所选 ${ids.length} 条告警？`, '批量恢复', {
    type: 'warning',
    confirmButtonText: '恢复'
  })
  batchLoading.value = true
  try {
    const n = await batchRecoverAlerts(ids)
    ElMessage.success(`已恢复 ${n} 条`)
    selected.value = []
    tableRef.value?.reload()
  } finally {
    batchLoading.value = false
  }
}

const router = useRouter()

/** 告警一键转工单：标题缺省取告警摘要；成功后提示可跳工单页 */
async function onTransfer(row: { id: number; message?: string }) {
  await ElMessageBox.confirm(
    `将告警「${row.message ?? '#' + row.id}」转为运维工单？`,
    '转工单',
    { type: 'warning', confirmButtonText: '转单' }
  )
  await createFromAlert(row.id)
  ElMessage.success('已生成工单')
  router.push('/workorders')
}

// SSE 实时告警：只负责刷新本页列表（R52 实测：全局弹窗已由 BasicLayout 统一订阅，
// 页面内再弹会重复出两条）。轮询兜底仍在 usePageData/手动刷新。
const offRealtime = subscribeRealtime((event) => {
  if (event === 'alert.fired') tableRef.value?.reload()
})
onUnmounted(() => offRealtime())
async function onBatchTransfer() {
  const rows = selected.value.filter((r) => r.status !== 'recovered')
  if (!rows.length) return ElMessage.warning('请选择要转工单的告警')
  await ElMessageBox.confirm(`确认将所选 ${rows.length} 条告警转为工单？`, '批量转工单', { type: 'warning', confirmButtonText: '转单' })
  batchLoading.value = true
  try {
    let created = 0
    for (const r of rows) {
      try { await createFromAlert(r.id); created++ } catch { /* 单条失败跳过，不掩盖成功项 */ }
    }
    if (created) {
      ElMessage.success(`已生成 ${created} 条工单`)
      void router.push('/workorders')
    } else ElMessage.error('转单失败，请检查告警是否重复转单')
  } finally {
    batchLoading.value = false
  }
}
</script>

<style scoped>
/* 批量恢复条（R109）：此前类名无样式定义，390px 窄屏下裸文本混在筛选器行里无强调 */
.batch-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-basis: 100%;
  padding: 8px 12px;
  background: var(--el-color-success-light-9);
  border: 1px solid var(--el-color-success-light-7);
  border-radius: var(--radius-card, 8px);
}
.batch-count {
  color: var(--el-color-success-dark-2);
  font-size: 13px;
}
</style>
