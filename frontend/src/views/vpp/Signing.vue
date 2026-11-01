<template>
  <PageContainer>
    <template #title>签约管理</template>
    <template #description>虚拟电厂可调资源签约档案</template>

    <ProTable :loader="loadSignings">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点名称" min-width="190" show-overflow-tooltip>
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column label="可调容量(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.adjustableKw) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status === 'signed' ? 'signed' : 'unsigned'" />
        </template>
      </el-table-column>
      <el-table-column label="签约日期" width="120">
        <template #default="{ row }">{{ row.startDate || '--' }}</template>
      </el-table-column>
      <el-table-column label="到期日期" width="120">
        <template #default="{ row }">{{ row.endDate || '--' }}</template>
      </el-table-column>
    </ProTable>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import { listSignings, type VppSigning } from '@/api/vpp'
import { listSites, type Site } from '@/api/site'

const sites = ref<Site[]>([])

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
})

function siteName(siteId?: number): string {
  return sites.value.find((s) => s.id === siteId)?.name ?? (siteId == null ? '--' : `#${siteId}`)
}

/** 后端裸数组非分页：客户端切片（签约数据量小，全量拉取可接受） */
async function loadSignings(params: { page: number; size: number }) {
  const rows = await listSignings()
  const start = (params.page - 1) * params.size
  return { records: rows.slice(start, start + params.size), total: rows.length }
}
</script>
