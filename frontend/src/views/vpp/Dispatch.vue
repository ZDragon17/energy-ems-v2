<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>VPP调度记录</span>
      </div>
    </template>

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="siteName" label="站点名称" min-width="160" />
      <el-table-column prop="dispatchType" label="调度类型" width="120">
        <template #default="{ row }">
          <el-tag :type="row.dispatchType === 'peak' ? 'danger' : 'warning'">
            {{ row.dispatchType === 'peak' ? '削峰' : '填谷' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="powerKw" label="调度功率(kW)" width="130" />
      <el-table-column prop="duration" label="调度时长" width="110" />
      <el-table-column prop="status" label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 'done' ? 'success' : 'primary'">
            {{ row.status === 'done' ? '已完成' : '执行中' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="dispatchTime" label="调度时间" width="160" />
    </el-table>

    <el-pagination
      class="pager"
      v-model:current-page="page"
      v-model:page-size="pageSize"
      :total="total"
      layout="total, prev, pager, next"
    />
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import request, { type PageResult } from '@/api/request'

interface DispatchItem {
  id: number
  siteName: string
  dispatchType: string
  powerKw: number
  duration: string
  status: string
  dispatchTime: string
}

const list = ref<DispatchItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)

async function loadData() {
  loading.value = true
  try {
    const res = await request.get<unknown, PageResult<DispatchItem>>('/vpp/dispatches', { params: { page: page.value, size: pageSize.value } })
    list.value = res?.records || res?.list || []
    total.value = res?.total || 0
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadData()
})
</script>

<style scoped>
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.pager {
  margin-top: 16px;
  justify-content: flex-end;
}
</style>
