<template>
  <PageContainer>
    <template #title>厂商品牌</template>
    <template #description>
      平台共享目录 · 接入厂商/品牌维度（产品归属、接入对接联系信息）· 维护仅超级管理员
    </template>
    <template #actions>
      <el-button v-if="canManage" type="primary" @click="openDialog()">新建厂商</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadMfrs" :default-page-size="20">
      <el-table-column prop="name" label="厂商名称" min-width="160" />
      <el-table-column prop="contact" label="联系人/联系方式" min-width="160" show-overflow-tooltip />
      <el-table-column prop="website" label="官网" min-width="180" show-overflow-tooltip />
      <el-table-column prop="remark" label="备注" min-width="180" show-overflow-tooltip />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.enabled === 1 ? 'enabled' : 'disabled'" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <template v-if="canManage">
            <el-button link type="primary" @click="openDialog(row)">编辑</el-button>
            <el-button link type="danger" @click="onDelete(row)">删除</el-button>
          </template>
          <span v-else class="readonly-tip">平台维护</span>
        </template>
      </el-table-column>
    </ProTable>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑厂商' : '新建厂商'"
      :size="460"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="厂商名称" required>
          <el-input v-model="form.name" placeholder="如 阳光电源" />
        </el-form-item>
        <el-form-item label="联系人/联系方式">
          <el-input v-model="form.contact" placeholder="姓名 / 电话 / 邮箱" />
        </el-form-item>
        <el-form-item label="官网">
          <el-input v-model="form.website" placeholder="https://..." />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
          <div class="form-tip">停用后不再出现在新建产品选项中，既有产品不受影响</div>
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { useUserStore } from '@/stores/user'
import {
  listManufacturers,
  createManufacturer,
  updateManufacturer,
  deleteManufacturer,
  type Manufacturer
} from '@/api/product'

const userStore = useUserStore()
const canManage = computed(() => userStore.isSuperAdmin)
const tableRef = ref<InstanceType<typeof ProTable>>()
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive<Partial<Manufacturer>>({ name: '', contact: '', website: '', remark: '', enabled: 1 })

async function loadMfrs(params: { page: number; size: number }) {
  const all = await listManufacturers(true)
  const start = (params.page - 1) * params.size
  return { records: all.slice(start, start + params.size), total: all.length }
}

function openDialog(row?: Manufacturer) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, name: '', contact: '', website: '', remark: '', enabled: 1 })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (!form.name) {
    ElMessage.warning('厂商名称必填')
    return
  }
  saving.value = true
  try {
    if (form.id) {
      await updateManufacturer(form.id, form)
    } else {
      await createManufacturer(form)
    }
    ElMessage.success('已保存')
    dialogVisible.value = false
    tableRef.value?.reload?.()
  } finally {
    saving.value = false
  }
}

async function onDelete(row: Manufacturer) {
  await ElMessageBox.confirm(`删除厂商「${row.name}」？被产品引用时将拒绝删除。`, '删除确认', { type: 'warning' })
  try {
    await deleteManufacturer(row.id)
    ElMessage.success('已删除')
    tableRef.value?.reload?.()
  } catch (e) {
    /* 409 引用阻断：request 层已提示，保持页面 */
  }
}
</script>

<style scoped>
.form-tip {
  font-size: 12px;
  color: var(--text-muted);
  margin-top: 4px;
}
.readonly-tip {
  font-size: 12px;
  color: var(--text-muted);
}
</style>
