<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>设备管理</span>
        <el-button type="primary" @click="openDialog()">新建设备</el-button>
      </div>
    </template>

    <el-input
      v-model="keyword"
      placeholder="搜索设备名"
      clearable
      style="width: 240px; margin-bottom: 12px"
      @change="onSearch"
    />

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="name" label="设备名称" min-width="160" />
      <el-table-column prop="type" label="类型" width="120" />
      <el-table-column prop="siteId" label="站点ID" width="100" />
      <el-table-column prop="soc" label="SOC(%)" width="100">
        <template #default="{ row }">{{ row.soc?.toFixed(2) ?? '-' }}</template>
      </el-table-column>
      <el-table-column prop="powerKw" label="功率(kW)" width="110">
        <template #default="{ row }">{{ row.powerKw?.toFixed(2) ?? '-' }}</template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="100" />
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <el-button size="small" @click="openDialog(row)">编辑</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      class="pager"
      v-model:current-page="page"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next"
      @size-change="loadData"
      @current-change="loadData"
    />

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑设备' : '新建设备'" width="480px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="类型">
          <el-input v-model="form.type" placeholder="如：PCS / BMS / 电表" />
        </el-form-item>
        <el-form-item label="站点ID">
          <el-input-number v-model="form.siteId" :min="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="onSave">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listDevices, createDevice, updateDevice, deleteDevice, type Device } from '@/api/device'

const list = ref<Device[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const keyword = ref('')
const loading = ref(false)
const dialogVisible = ref(false)
const form = reactive<Partial<Device>>({ name: '', type: '', siteId: undefined })

async function loadData() {
  loading.value = true
  try {
    const r = await listDevices({
      page: page.value,
      pageSize: pageSize.value,
      keyword: keyword.value || undefined
    })
    list.value = Array.isArray(r) ? r : r.records || r.list || []
    total.value = Array.isArray(r) ? r.length : r.total || 0
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function onSearch() {
  page.value = 1
  loadData()
}

function openDialog(row?: Device) {
  if (row) Object.assign(form, row)
  else Object.assign(form, { id: undefined, name: '', type: '', siteId: undefined })
  dialogVisible.value = true
}

async function onSave() {
  if (form.id) await updateDevice(form.id, form)
  else await createDevice(form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  loadData()
}

async function onDelete(row: Device) {
  await ElMessageBox.confirm(`确认删除设备「${row.name}」？`, '提示', { type: 'warning' })
  await deleteDevice(row.id)
  ElMessage.success('已删除')
  loadData()
}

onMounted(loadData)
</script>

<style scoped>
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
  display: flex;
}
</style>
