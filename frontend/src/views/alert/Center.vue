<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>告警列表</span>
        <el-select
          v-model="filterLevel"
          placeholder="全部级别"
          clearable
          style="width: 140px"
          @change="onFilter"
        >
          <el-option label="紧急" value="urgent" />
          <el-option label="重要" value="important" />
          <el-option label="提示" value="info" />
        </el-select>
      </div>
    </template>

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="title" label="标题" min-width="200" />
      <el-table-column prop="deviceName" label="设备" width="160" />
      <el-table-column prop="level" label="级别" width="100">
        <template #default="{ row }">
          <el-tag :type="tagType(row.level)">{{ levelText(row.level) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="110">
        <template #default="{ row }">{{ statusText(row.status) }}</template>
      </el-table-column>
      <el-table-column prop="createdAt" label="时间" width="180" />
      <el-table-column label="操作" width="170">
        <template #default="{ row }">
          <el-button size="small" type="primary" :disabled="row.status !== 'active'" @click="ack(row)">
            确认
          </el-button>
          <el-button
            size="small"
            type="success"
            :disabled="row.status === 'recovered'"
            @click="recover(row)"
          >
            恢复
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      class="pager"
      v-model:current-page="page"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next"
      @size-change="loadData"
      @current-change="loadData"
    />
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { listAlerts, ackAlert, recoverAlert, type AlertItem, type AlertLevel } from '@/api/alert'

const list = ref<AlertItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const filterLevel = ref('')
const loading = ref(false)

async function loadData() {
  loading.value = true
  try {
    const r = await listAlerts({
      page: page.value,
      pageSize: pageSize.value,
      level: filterLevel.value || undefined
    })
    // 后端 MyBatis-Plus Page 序列化为 records，兼容 list 两种形状
    const rows = (r as unknown as { records?: AlertItem[] })?.records || r.list || []
    list.value = rows
    total.value = r.total || 0
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function onFilter() {
  page.value = 1
  loadData()
}

function tagType(level: AlertLevel) {
  return level === 'urgent' ? 'danger' : level === 'important' ? 'warning' : 'primary'
}
function levelText(level: AlertLevel) {
  return level === 'urgent' ? '紧急' : level === 'important' ? '重要' : '提示'
}
function statusText(s: AlertItem['status']) {
  return s === 'active' ? '活动' : s === 'acknowledged' ? '已确认' : '已恢复'
}

async function ack(row: AlertItem) {
  await ackAlert(row.id)
  row.status = 'acknowledged'
}
async function recover(row: AlertItem) {
  await recoverAlert(row.id)
  row.status = 'recovered'
}

onMounted(loadData)
</script>

<style scoped>
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
  display: flex;
}
</style>
