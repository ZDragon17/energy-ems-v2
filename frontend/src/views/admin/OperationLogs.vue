<template>
  <PageContainer>
    <template #title>操作日志</template>
    <template #description>平台操作审计记录</template>

    <ProTable :loader="loadLogs">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="username" label="操作人" width="120" />
      <el-table-column prop="action" label="动作" width="130" />
      <!-- 后端 SysOperationLog 无 target/detail 字段，改绑 module 与 params（入参快照已脱敏） -->
      <el-table-column prop="module" label="模块" min-width="120" show-overflow-tooltip />
      <el-table-column prop="params" label="入参" min-width="220" show-overflow-tooltip />
      <el-table-column prop="ip" label="IP" width="130" />
      <el-table-column label="时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtTime } from '@/utils/format'
import request from '@/api/request'

/** 后端 /api/operation-logs（page/size 参数），返回 MP Page（records） */
async function loadLogs(params: { page: number; size: number }) {
  return request.get<unknown, { records?: unknown[]; total: number }>('/operation-logs', {
    params: { page: params.page, size: params.size }
  })
}
</script>
