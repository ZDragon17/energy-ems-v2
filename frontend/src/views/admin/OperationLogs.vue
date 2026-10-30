<template>
  <el-card shadow="never">
    <template #header>操作日志</template>

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="username" label="操作人" width="140" />
      <el-table-column prop="action" label="操作" width="180" />
      <el-table-column prop="target" label="对象" width="180" />
      <el-table-column prop="detail" label="详情" min-width="240" show-overflow-tooltip />
      <el-table-column prop="ip" label="IP" width="140" />
      <el-table-column prop="createdAt" label="时间" width="180" />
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
import request from '@/api/request'

interface LogRow {
  id: number
  username: string
  action: string
  target?: string
  detail?: string
  ip?: string
  createdAt: string
}

const list = ref<LogRow[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)

async function loadData() {
  loading.value = true
  try {
    // 后端 /api/operation-logs（本夜补齐的 Controller），返回 MP Page（records）
    const r = await request.get<unknown, { records?: LogRow[]; list?: LogRow[]; total: number }>('/operation-logs', {
      params: { page: page.value, size: pageSize.value }
    })
    list.value = r.records || r.list || []
    total.value = r.total
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

onMounted(loadData)
</script>

<style scoped>
.pager {
  margin-top: 12px;
  justify-content: flex-end;
  display: flex;
}
</style>
