<template>
  <PageContainer>
    <template #title>调度记录</template>
    <template #description>虚拟电厂响应调度的执行历史</template>

    <ProTable :loader="loadDispatches">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点名称" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ signingLabel(row.signingId) }}</template>
      </el-table-column>
      <el-table-column label="削峰功率(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.reductionKw) }}</template>
      </el-table-column>
      <el-table-column label="响应时长(h)" width="110">
        <template #default="{ row }">{{ fmtNum(row.hours) }}</template>
      </el-table-column>
      <el-table-column label="调度日期" width="120">
        <template #default="{ row }">{{ row.dispatchDate || '--' }}</template>
      </el-table-column>
      <el-table-column label="备注" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">{{ row.remark || '--' }}</template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtNum } from '@/utils/format'
import { listDispatches, listSignings, type VppSigning } from '@/api/vpp'
import { listSites, type Site } from '@/api/site'

const sites = ref<Site[]>([])
const signings = ref<VppSigning[]>([])

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
  listSignings()
    .then((rows) => {
      signings.value = rows
    })
    .catch(() => { /* 签约映射缺失时降级 #id */ })
})

function signingLabel(signingId: number): string {
  const signing = signings.value.find((s) => s.id === signingId)
  if (!signing) return `#${signingId}`
  return sites.value.find((s) => s.id === signing.siteId)?.name ?? `#${signing.siteId}`
}

/** 后端裸数组非分页：客户端切片，按调度日期倒序 */
async function loadDispatches(params: { page: number; size: number }) {
  const rows = await listDispatches()
  rows.sort((a, b) => (a.dispatchDate < b.dispatchDate ? 1 : -1))
  const start = (params.page - 1) * params.size
  return { records: rows.slice(start, start + params.size), total: rows.length }
}
</script>
