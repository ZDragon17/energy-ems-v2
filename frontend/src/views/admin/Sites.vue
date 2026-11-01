<template>
  <PageContainer>
    <template #title>站点管理</template>
    <template #description>储能站点档案与容量配置</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建站点</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadSites">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="搜索站点名"
          clearable
          style="width: 240px"
          @change="refresh"
        />
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="站点名称" min-width="170" />
      <el-table-column prop="address" label="地址" min-width="220" show-overflow-tooltip />
      <el-table-column label="容量(kVA)" width="110">
        <template #default="{ row }">{{ fmtNum(row.capacityKva) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="openDialog(row)">编辑</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑站点' : '新建站点'" width="480px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="地址">
          <el-input v-model="form.address" />
        </el-form-item>
        <el-form-item label="容量(kVA)">
          <el-input-number v-model="form.capacityKva" :min="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="onSave">保存</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import { listSites, createSite, updateSite, deleteSite, type Site } from '@/api/site'

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const form = reactive<Partial<Site>>({ name: '', address: '', capacityKva: 0 })

async function loadSites(params: { page: number; size: number }) {
  return listSites({
    pageNum: params.page,
    pageSize: params.size,
    name: keyword.value || undefined
  }) as Promise<{ records?: unknown[]; list?: unknown[]; total?: number }>
}

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: Site) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, name: '', address: '', capacityKva: 0, status: 'active' })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (form.id) await updateSite(form.id, form)
  else await createSite(form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: Site) {
  await ElMessageBox.confirm(`确认删除站点「${row.name}」？`, '提示', { type: 'warning' })
  await deleteSite(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>
