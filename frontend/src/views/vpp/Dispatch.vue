<template>
  <PageContainer>
    <template #title>调度记录</template>
    <template #description>虚拟电厂响应调度的执行历史</template>

    <ProTable :loader="loadDispatches">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="siteName" label="站点名称" min-width="180" show-overflow-tooltip />
      <el-table-column prop="dispatchType" label="调度类型" width="120" />
      <el-table-column label="功率(kW)" width="110">
        <template #default="{ row }">{{ fmtNum(row.powerKw) }}</template>
      </el-table-column>
      <el-table-column prop="duration" label="时长" width="100" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="调度时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.dispatchTime, true) }}</template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum, fmtTime } from '@/utils/format'
import request from '@/api/request'

async function loadDispatches(params: { page: number; size: number }) {
  return request.get<unknown, { records?: unknown[]; list?: unknown[]; total?: number }>(
    '/vpp/dispatches', { params: { page: params.page, size: params.size } }
  )
}
</script>
