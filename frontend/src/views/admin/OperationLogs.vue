<template>
  <PageContainer>
    <template #title>操作日志</template>
    <template #description>平台操作审计记录</template>
    <ProTable ref="tableRef" :loader="loadLogs">
      <template #search>
        <el-input
          v-model="query.username"
          placeholder="按操作人搜索"
          clearable
          style="width: 200px"
          @change="refresh"
        />
        <el-select
          v-model="query.module"
          placeholder="全部模块"
          clearable
          filterable
          style="width: 180px"
          @change="refresh"
        >
          <el-option v-for="m in moduleOptions" :key="m" :label="m" :value="m" />
        </el-select>
      </template>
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
import { onMounted, reactive, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtTime } from '@/utils/format'
import request from '@/api/request'

const tableRef = ref<InstanceType<typeof ProTable>>()
const query = reactive({ username: '', module: '' })
/** 模块选项：从已加载数据动态提取（不预置硬编码清单，随操作自然增多） */
const moduleOptions = ref<string[]>([])

/** 后端 /api/operation-logs（page/size/username/module），返回 MP Page（records） */
async function loadLogs(params: { page: number; size: number }) {
  const res = await request.get<unknown, { records?: Array<{ module?: string }>; total: number }>(
    '/operation-logs',
    {
      params: {
        page: params.page,
        size: params.size,
        username: query.username || undefined,
        module: query.module || undefined
      }
    }
  )
  // 汇总去重出新模块选项（不阻塞渲染）
  const known = new Set(moduleOptions.value)
  for (const r of res.records ?? []) {
    if (r.module && !known.has(r.module)) {
      known.add(r.module)
      moduleOptions.value = [...known].sort()
    }
  }
  return res
}

function refresh() {
  tableRef.value?.refresh()
}

onMounted(refresh)
</script>
