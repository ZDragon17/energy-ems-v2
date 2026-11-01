<template>
  <PageContainer>
    <template #title>告警中心</template>
    <template #description>设备告警的确认与恢复处理</template>

    <ProTable ref="tableRef" :loader="loadAlerts">
      <template #search>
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
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="message" label="告警内容" min-width="260" show-overflow-tooltip />
      <el-table-column label="设备" width="170">
        <template #default="{ row }">{{ deviceName(row.deviceId) }}</template>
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
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" :disabled="row.status !== 'active'" @click="onAck(row)">
            确认
          </el-button>
          <el-button size="small" type="success" :disabled="row.status === 'recovered'" @click="onRecover(row)">
            恢复
          </el-button>
        </template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtTime } from '@/utils/format'
import { listAlerts, ackAlert, recoverAlert } from '@/api/alert'
import { listDevices } from '@/api/device'

/**
 * A2 硬伤修复：绑定后端真实字段 message/occurTime/deviceId
 * （旧页绑 title/deviceName/createdAt 三列全空）；ack 状态显示"已确认"非"已恢复"。
 * 设备名由 devices 列表本地映射（deviceId → name），拉取失败降级显示 #id。
 */
const tableRef = ref<InstanceType<typeof ProTable>>()
const level = ref('')
const status = ref('')

const deviceNames = ref<Record<number, string>>({})
listDevices({ page: 1, pageSize: 500 })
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
    ...(status.value ? { status: status.value } : {})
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
</script>
