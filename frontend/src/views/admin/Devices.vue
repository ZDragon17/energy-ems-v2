<template>
  <PageContainer>
    <template #title>设备列表</template>
    <template #description>全部接入设备的运行状态总览</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建设备</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadDevices">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="搜索设备名"
          clearable
          style="width: 220px"
          @change="refresh"
        />
        <el-select v-model="siteId" placeholder="全部站点" clearable style="width: 180px" @change="refresh">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="设备名称" min-width="160" />
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ typeOf(row) }}</template>
      </el-table-column>
      <el-table-column label="所属站点" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column label="SOC(%)" width="90">
        <template #default="{ row }">{{ row.soc == null ? '--' : fmtNum(row.soc) }}</template>
      </el-table-column>
      <el-table-column label="功率(kW)" width="100">
        <template #default="{ row }">{{ row.powerKw == null ? '--' : fmtNum(row.powerKw) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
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

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑设备' : '新建设备'" width="480px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="form.type" placeholder="选择设备类型">
            <el-option v-for="t in DEVICE_TYPES" :key="t" :label="t" :value="t" />
          </el-select>
        </el-form-item>
        <el-form-item label="所属站点">
          <el-select v-model="form.siteId" placeholder="选择站点">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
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
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import { listDevices, createDevice, updateDevice, deleteDevice, type Device } from '@/api/device'
import { listSites, type Site } from '@/api/site'
import { listProducts, type ProductTemplate } from '@/api/product'

const DEVICE_TYPES = ['PCS', 'BMS', '电表', '逆变器', '充电桩', '气象站']

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const siteId = ref<number | undefined>()
const sites = ref<Site[]>([])
const productCategory = ref<Record<number, string>>({})
const dialogVisible = ref(false)
const form = reactive<Partial<Device>>({ name: '', type: 'PCS', siteId: undefined })

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 100 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 筛选下拉空态 */ })
  // 设备类型经 productId → 产品模板 category 关联（devices 行本身无 type 字段）
  listProducts()
    .then((ps: ProductTemplate[]) => {
      const map: Record<number, string> = {}
      for (const p of ps) map[p.id] = p.category
      productCategory.value = map
    })
    .catch(() => { /* 类型列降级显示 -- */ })
})

function typeOf(row: Device): string {
  return (row.productId != null ? productCategory.value[row.productId] : undefined) ?? row.type ?? '--'
}

function siteName(siteId?: number): string {
  return sites.value.find((s) => s.id === siteId)?.name ?? (siteId == null ? '--' : `#${siteId}`)
}

async function loadDevices(params: { page: number; size: number }) {
  const res = await listDevices({
    page: params.page,
    pageSize: params.size,
    siteId: siteId.value || undefined,
    keyword: keyword.value || undefined
  })
  if (Array.isArray(res)) {
    // 后端该接口非分页实现时返回数组：本地按页切
    return { records: res as unknown[], total: res.length }
  }
  return res as { records?: unknown[]; list?: unknown[]; total?: number }
}

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: Device) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, name: '', type: 'PCS', siteId: undefined })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (form.id) await updateDevice(form.id, form)
  else await createDevice(form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: Device) {
  await ElMessageBox.confirm(`确认删除设备「${row.name}」？`, '提示', { type: 'warning' })
  await deleteDevice(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>
