<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>VPP签约管理</span>
      </div>
    </template>

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="siteName" label="站点名称" min-width="180" />
      <el-table-column prop="capacityKw" label="可调容量(kW)" width="140" />
      <el-table-column prop="status" label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'active' ? 'success' : 'info'">
            {{ row.status === 'active' ? '已签约' : '已解约' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="startDate" label="签约日期" width="120" />
      <el-table-column label="操作" width="150">
        <template #default="{ row }">
          <el-button size="small" type="primary">详情</el-button>
        </template>
      </el-table-column>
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

interface SigningItem {
  id: number
  siteName: string
  capacityKw: number
  status: string
  startDate: string
}

const list = ref<SigningItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)

async function loadData() {
  loading.value = true
  try {
    const res = await request.get<unknown, PageResult<SigningItem>>('/vpp/signings', { params: { page: page.value, size: pageSize.value } })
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
