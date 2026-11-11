<template>
  <PageContainer>
    <template #title>运维工单</template>
    <template #description>告警一键转单 · 状态流转留痕 · 处理闭环</template>

    <ProTable ref="tableRef" :loader="loadOrders">
      <template #search>
        <el-select v-model="status" placeholder="全部状态" clearable style="width: 140px" @change="refresh">
          <el-option label="待处理" value="open" />
          <el-option label="处理中" value="processing" />
          <el-option label="已处理" value="resolved" />
          <el-option label="已关闭" value="closed" />
        </el-select>
        <el-select v-model="siteId" placeholder="全部站点" clearable filterable style="width: 180px" @change="refresh">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-button size="default" type="primary" plain @click="openCreate">新建工单</el-button>
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="title" label="标题" min-width="220" show-overflow-tooltip />
      <el-table-column label="来源" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.alertRecordId" size="small" type="warning">告警</el-tag>
          <el-tag v-else size="small" type="info">手工</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="优先级" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.priority" />
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <!-- 站点列（R48 实测）：筛选支持站点但列表不显示归属，筛完看不出是哪个站 -->
      <el-table-column label="站点" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column label="处理人" width="120">
        <template #default="{ row }">{{ assigneeLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="创建时间" width="150">
        <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="280" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === 'open'" size="small" type="primary" plain @click="onTransition(row, 'start')">
            开始处理
          </el-button>
          <el-button
            v-if="row.status === 'processing'"
            size="small"
            type="success"
            plain
            @click="onResolve(row)"
          >
            处理完毕
          </el-button>
          <el-button v-if="canAssign && row.status !== 'closed'" size="small" type="warning" plain @click="openAssign(row)">
            派单
          </el-button>
          <el-button v-if="row.status !== 'closed'" size="small" type="danger" plain @click="onTransition(row, 'close')">
            关闭
          </el-button>
          <el-button size="small" text type="primary" @click="openDetail(row)">详情</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 新建/详情 -->
    <FormDrawer v-model="createVisible" title="新建工单" size="460px" :loading="saving" @submit="onSave">
      <el-form :model="form" label-width="80px">
        <el-form-item label="站点" required>
          <el-select v-model="form.siteId" style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题" required>
          <el-input v-model="form.title" maxlength="128" placeholder="1-128 字" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="3" maxlength="512" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-radio-group v-model="form.priority">
            <el-radio-button value="urgent">紧急</el-radio-button>
            <el-radio-button value="high">高</el-radio-button>
            <el-radio-button value="normal">普通</el-radio-button>
            <el-radio-button value="low">低</el-radio-button>
          </el-radio-group>
        </el-form-item>
      </el-form>
    </FormDrawer>

    <el-dialog v-model="detailVisible" title="工单详情" width="640px" append-to-body>
      <template v-if="detail">
        <el-descriptions :column="2" size="small" border>
          <el-descriptions-item label="标题" :span="2">{{ detail.order.title }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <StatusTag :value="detail.order.status" />
          </el-descriptions-item>
          <el-descriptions-item label="优先级">
            <StatusTag :value="detail.order.priority" />
          </el-descriptions-item>
          <el-descriptions-item label="来源" :span="2">
            {{ detail.order.alertRecordId ? `告警 #${detail.order.alertRecordId}` : '手工建单' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.order.resolveNote" label="处理说明" :span="2">
            {{ detail.order.resolveNote }}
          </el-descriptions-item>
        </el-descriptions>
        <el-timeline style="margin-top: 16px">
          <el-timeline-item
            v-for="e in (detail.events as WorkOrderEvent[])"
            :key="e.id"
            :timestamp="fmtTime(e.createTime, true)"
            :type="e.toStatus === 'closed' ? 'success' : e.toStatus === 'resolved' ? 'primary' : undefined"
          >
            {{ ACTION_LABELS[e.action] ?? e.action }}
            <span v-if="e.note" style="color: var(--text-secondary, #909399)">· {{ e.note }}</span>
          </el-timeline-item>
        </el-timeline>
      </template>
    </el-dialog>

    <!-- 派单：复用 /system/users 映射，后端限 SUPER_ADMIN|admin 故入口同口径隐藏 -->
    <el-dialog v-model="assignVisible" title="派单" width="420px" append-to-body>
      <el-form label-width="80px">
        <el-form-item label="工单"><span>{{ assignRow?.title }}</span></el-form-item>
        <el-form-item label="处理人">
          <el-select v-model="assignTargetId" placeholder="选择处理人" filterable style="width: 100%">
            <el-option v-for="u in assignOptions" :key="u.value" :label="u.label" :value="u.value" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="assignSaving" @click="onAssign">确认派单</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { fmtTime } from '@/utils/format'
import { listSites, type Site } from '@/api/site'
import {
  listWorkOrders,
  getWorkOrder,
  createWorkOrder,
  transitionWorkOrder,
  assignWorkOrder,
  type WorkOrder,
  type WorkOrderEvent
} from '@/api/workorder'
import request from '@/api/request'
import { subscribeRealtime } from '@/api/realtime'
import { useUserStore } from '@/stores/user'
import { onUnmounted } from 'vue'

// 流转留痕 action 是后端英文动词（WorkOrderService：create/assign/start/resolve/close），
// 时间线展示中文映射，未知动作原样兜底
const ACTION_LABELS: Record<string, string> = {
  create: '创建工单',
  assign: '派单',
  start: '开始处理',
  resolve: '处理完毕',
  close: '关闭工单'
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const status = ref('')
const siteId = ref<number | undefined>()
const createVisible = ref(false)
const detailVisible = ref(false)
const saving = ref(false)
const sites = ref<Site[]>([])
const detail = ref<{ order: WorkOrder; events: unknown[] } | null>(null)

/** 站点名映射（列表站点列；站点未加载时降级 #id） */
function siteName(id?: number) {
  if (id == null) return '--'
  return sites.value.find((s) => s.id === id)?.name ?? `#${id}`
}

/** 处理人昵称映射（R108）：/system/users 为 admin 角色接口，普通用户 403 静默降级 #id */
const userNames = ref<Record<number, string>>({})
function assigneeLabel(row: WorkOrder) {
  if (row.assigneeId == null) return '--'
  const name = userNames.value[row.assigneeId]
  return name ? `${name} (#${row.assigneeId})` : `#${row.assigneeId}`
}
/** 初始化回填处理人映射；派单弹窗打开时重取，保证新建用户可选、时序失败可恢复 */
function loadUsers() {
  return request
    .get<unknown, { records?: Array<{ id: number; nickname?: string; username?: string }> }>('/system/users', {
      params: { pageNum: 1, pageSize: 500 }
    })
    .then((res) => {
      const rows = res?.records ?? []
      const map: Record<number, string> = {}
      for (const u of rows) if (u?.id != null) map[u.id] = u.nickname || u.username || ''
      userNames.value = map
    })
    .catch(() => {
      /* 无用户列表权限：保持 #id 降级 */
    })
}
loadUsers()

const userStore = useUserStore()
/** 后端 /{id}/assign 限 SUPER_ADMIN|admin；前端同口径隐藏入口，避免普通用户点了才 403 */
const canAssign = computed(() => userStore.isAdmin || userStore.isSuperAdmin)
const assignOptions = computed(() =>
  Object.entries(userNames.value)
    .filter(([, name]) => !!name)
    .map(([id, name]) => ({ value: Number(id), label: `${name} (#${id})` }))
)
const assignVisible = ref(false)
const assignRow = ref<WorkOrder | null>(null)
const assignTargetId = ref<number | undefined>()
const assignSaving = ref(false)

const form = ref<Partial<WorkOrder>>({ siteId: undefined, title: '', description: '', priority: 'normal' })

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length && !form.value.siteId) {
      form.value.siteId = rows[0].id
    }
  })
  .catch(() => { /* 站点加载失败时建单不可用，列表仍可看 */ })

async function loadOrders(params: { page: number; size: number }) {
  const res = await listWorkOrders({
    status: status.value || undefined,
    siteId: siteId.value || undefined
  })
  const rows = (Array.isArray(res) ? res : []) as WorkOrder[]
  // ProTable 分页：后端当前返回全量列表，内存分页（工单量级小）
  const start = (params.page - 1) * params.size
  return {
    records: rows.slice(start, start + params.size),
    total: rows.length
  }
}

function refresh() {
  tableRef.value?.refresh()
}

function openCreate() {
  form.value = { siteId: sites.value[0]?.id, title: '', description: '', priority: 'normal' }
  createVisible.value = true
}

async function onSave() {
  if (!form.value.title?.trim()) {
    ElMessage.warning('请填写标题')
    return
  }
  saving.value = true
  try {
    await createWorkOrder(form.value)
    ElMessage.success('已创建')
    createVisible.value = false
    refresh()
  } finally {
    saving.value = false
  }
}

async function onTransition(row: WorkOrder, action: 'start' | 'close') {
  if (action === 'close') {
    await ElMessageBox.confirm(`关闭工单「${row.title}」？`, '确认', { type: 'warning' })
  }
  await transitionWorkOrder(row.id!, action)
  ElMessage.success('已更新')
  refresh()
}

async function onResolve(row: WorkOrder) {
  const { value } = await ElMessageBox.prompt('请填写处理说明（必填）', `处理完毕：${row.title}`, {
    inputValidator: (v: string) => (v && v.trim() ? true : '处理说明不能为空')
  })
  await transitionWorkOrder(row.id!, 'resolve', value)
  ElMessage.success('已处理完毕')
  refresh()
}

async function openAssign(row: WorkOrder) {
  assignRow.value = row
  assignTargetId.value = row.assigneeId ?? undefined
  assignVisible.value = true
  loadUsers()
}

async function onAssign() {
  if (assignTargetId.value == null) {
    ElMessage.warning('请选择处理人')
    return
  }
  if (!assignRow.value?.id) return
  assignSaving.value = true
  try {
    await assignWorkOrder(assignRow.value.id, assignTargetId.value)
    ElMessage.success('已派单')
    assignVisible.value = false
    refresh()
  } finally {
    assignSaving.value = false
  }
}

async function openDetail(row: WorkOrder) {
  detail.value = await getWorkOrder(row.id!)
  detailVisible.value = true
}

// SSE：工单状态被他人变更时刷新列表
const offRealtime = subscribeRealtime((event) => {
  if (event === 'workorder.changed') {
    refresh()
  }
})
onUnmounted(() => offRealtime())
</script>
