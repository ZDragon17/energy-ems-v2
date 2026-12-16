<template>
  <PageContainer>
    <template #title>设备管理</template>
    <template #description>按站点查看设备台账与运行状态</template>
    <template #actions>
      <!-- 写操作按后端 @SaCheckRole(admin) 对齐：普通用户隐藏写按钮 -->
      <el-button :loading="exporting" @click="onExport">导出台账</el-button>
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">新建设备</el-button>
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
      <el-table-column label="设备名称" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button link type="primary" @click="goDetail(row)">{{ row.name }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ typeOf(row) }}</template>
      </el-table-column>
      <el-table-column label="所属站点" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button v-if="row.siteId" link type="primary" @click="openSite(row.siteId)">{{ siteName(row.siteId) }}</el-button>
          <span v-else>--</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="goDetail(row)">详情</el-button>
          <el-button v-if="isAdmin" size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
          <el-button v-if="isAdmin" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑设备' : '新建设备'"
      :size="480"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <!-- siteId/productId/sn/name 均为后端 DeviceInstanceRequest 必填项，前端前置校验 -->
        <el-form-item label="产品模板" required>
          <el-select v-model="form.productId" placeholder="选择产品（决定设备类型）" style="width: 100%">
            <el-option
              v-for="p in products"
              :key="p.id"
              :label="`${categoryLabel(p.category)} · ${p.name}`"
              :value="p.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="设备 SN" required>
          <el-input v-model="form.sn" placeholder="设备序列号" />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="所属站点" required>
          <el-select v-model="form.siteId" placeholder="选择站点" style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useUserStore } from '@/stores/user'
import { listDevices, createDevice, updateDevice, deleteDevice, type Device } from '@/api/device'
import { exportDeviceLedger } from '@/api/device'
import { listSites, type Site } from '@/api/site'
import { listProducts, type ProductTemplate } from '@/api/product'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const exporting = ref(false)
/** 导出设备台账：与列表同站点筛选，blob 下载（产品维度由后端补齐） */
async function onExport() {
  exporting.value = true
  try {
    const blob = (await exportDeviceLedger({ siteId: siteId.value })) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `设备台账-${new Date().toISOString().slice(0, 10)}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}
const CATEGORY_LABELS: Record<string, string> = {
  pcs: 'PCS',
  inverter: '逆变器',
  meter: '电表',
  charger: '充电桩'
}

function categoryLabel(category?: string): string {
  return (category && CATEGORY_LABELS[category]) || category || '--'
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const router = useRouter()
const route = useRoute()
const keyword = ref('')
const siteId = ref<number | undefined>(route.query.siteId ? Number(route.query.siteId) : undefined)
const sites = ref<Site[]>([])
const products = ref<ProductTemplate[]>([])
const productCategory = ref<Record<number, string>>({})
const dialogVisible = ref(false)
const form = reactive<Partial<Device>>({ name: '', productId: undefined, sn: '', siteId: undefined })
/** 站点与设备字典：站点列表失败时筛选下拉降级为空，不阻塞主表 */

onMounted(() => {
  // 站点数可能超 100；后端 pageVisibleSites 对 pageSize 无服务端上限，
  // 放大到 500 一次性拉全（不改成分页加载，站点字典量级有限，一次拉全换取实现简单）
  listSites({ pageNum: 1, pageSize: 500 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 筛选下拉空态 */ })
  // 设备类型经 productId → 产品模板 category 关联（devices 行本身无 type 字段）；
  // 产品列表同时供新建/编辑弹窗选择
  listProducts()
    .then((ps: ProductTemplate[]) => {
      products.value = ps
      const map: Record<number, string> = {}
      for (const p of ps) map[p.id] = p.category
      productCategory.value = map
    })
    .catch(() => { /* 类型列降级显示 -- */ })
})

function typeOf(row: Device): string {
  const category = row.productId != null ? productCategory.value[row.productId] : undefined
  // 列表列与弹窗下拉同一中文映射（此前直出 pcs/inverter 原码，中英混杂）
  return categoryLabel(category)
}

function siteName(siteId?: number): string {
  return sites.value.find((s) => s.id === siteId)?.name ?? (siteId == null ? '--' : `#${siteId}`)
}

async function loadDevices(params: { page: number; size: number }) {
  const res = await listDevices({
    siteId: siteId.value || undefined
  })
  if (Array.isArray(res)) {
    // 后端该接口返回裸数组（仅支持 siteId 过滤，无 keyword/分页参数）：
    // keyword 客户端过滤 + 客户端切片分页
    const rows = res as Device[]
    const hit = keyword.value
      ? rows.filter((d) => (d.name ?? '').includes(keyword.value) || (d.sn ?? '').includes(keyword.value))
      : rows
    const start = (params.page - 1) * params.size
    return { records: hit.slice(start, start + params.size), total: hit.length }
  }
  return res as { records?: unknown[]; list?: unknown[]; total?: number }
}

function refresh() {
  tableRef.value?.refresh()
}

/** 详情页承载生命周期/密钥等只读+管理面板，列表页只做 CRUD */
function goDetail(row: Device) {
  void router.push({ path: `/devices/${row.id}`, query: siteId.value ? { siteId: String(siteId.value) } : undefined })
}

function openSite(id: number) {
  void router.push(`/sites/${id}`)
}

function openDialog(row?: Device) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, name: '', productId: undefined, sn: '', siteId: undefined })
  }
  dialogVisible.value = true
}

const saving = ref(false)
async function onSave() {
  // 后端 DeviceInstanceRequest：productId/siteId/sn/name 均必填（@NotNull/@NotBlank）
  if (!form.productId) {
    ElMessage.warning('请选择产品模板')
    return
  }
  if (!form.siteId) {
    ElMessage.warning('请选择所属站点')
    return
  }
  if (!form.sn?.trim()) {
    ElMessage.warning('请填写设备 SN')
    return
  }
  if (!form.name?.trim()) {
    ElMessage.warning('请填写设备名称')
    return
  }
  const payload = {
    name: form.name,
    productId: form.productId,
    sn: form.sn,
    siteId: form.siteId
  }
  saving.value = true
  try {
    if (form.id) await updateDevice(form.id, payload)
    else await createDevice(payload)
  } finally {
    saving.value = false
  }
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
