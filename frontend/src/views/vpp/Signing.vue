<template>
  <PageContainer>
    <template #title>签约管理</template>
    <template #description>虚拟电厂可调资源签约档案</template>

    <ProTable :loader="loadSignings">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="siteName" label="站点名称" min-width="190" show-overflow-tooltip />
      <el-table-column label="可调容量(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.capacityKw) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status === 'active' ? 'signed' : 'unsigned'" />
        </template>
      </el-table-column>
      <el-table-column label="签约日期" width="120">
        <template #default="{ row }">{{ row.startDate || '--' }}</template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import request from '@/api/request'

async function loadSignings(params: { page: number; size: number }) {
  return request.get<unknown, { records?: unknown[]; list?: unknown[]; total?: number }>(
    '/vpp/signings', { params: { page: params.page, size: params.size } }
  )
}
</script>
