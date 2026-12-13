<template>
  <PageContainer>
    <template #title>设备类型</template>
    <template #description>
      平台共享目录 · 设备类型维度（接入向导分组 / 产品目录归类 / 解码管线按类型码选协议）· 维护仅超级管理员
    </template>
    <template #actions>
      <el-button v-if="canManage" type="primary" @click="openDialog()">新建类型</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadTypes" :default-page-size="20">
      <el-table-column prop="sort" label="排序" width="70" />
      <el-table-column prop="code" label="类型码" width="140">
        <template #default="{ row }">
          <el-tag type="info" disable-transitions>{{ row.code }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="name" label="名称" min-width="140" />
      <el-table-column prop="description" label="描述" min-width="220" show-overflow-tooltip />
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
      :title="form.id ? '编辑设备类型' : '新建设备类型'"
      :size="460"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="类型码" required>
          <el-input v-model="form.code" placeholder="如 storage-rack / wind-pole" :disabled="!!form.id" />
          <div class="form-tip">小写字母开头的 2-32 位小写字母/数字/下划线；创建后不可改（产品按 code 归类）</div>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="如 储能机架" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="业务定位说明（展示在接入向导）" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="form.sort" :min="0" :max="999" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
          <div class="form-tip">停用后不再出现在新建产品选项中，既有产品与解码不受影响</div>
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { useUserStore } from '@/stores/user'
import {
  listDeviceTypes,
  createDeviceType,
  updateDeviceType,
  deleteDeviceType,
  type DeviceType
} from '@/api/product'

const userStore = useUserStore()
// 共享目录维护仅超管（后端角色门双层）；租户账号只读（所见即所得：按钮不出现）
const canManage = computed(() => userStore.isSuperAdmin)
const tableRef = ref<InstanceType<typeof ProTable>>()
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive<Partial<DeviceType>>({ code: '', name: '', description: '', sort: 0, enabled: 1 })

async function loadTypes(params: { page: number; size: number }) {
  const all = await listDeviceTypes(true)
  const start = (params.page - 1) * params.size
  return { records: all.slice(start, start + params.size), total: all.length }
}

function openDialog(row?: DeviceType) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, code: '', name: '', description: '', sort: 0, enabled: 1 })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (!form.code || !form.name) {
    ElMessage.warning('类型码与名称必填')
    return
  }
  saving.value = true
  try {
    if (form.id) {
      await updateDeviceType(form.id, form)
    } else {
      await createDeviceType(form)
    }
    ElMessage.success('已保存')
    dialogVisible.value = false
    tableRef.value?.reload?.()
  } finally {
    saving.value = false
  }
}

async function onDelete(row: DeviceType) {
  await ElMessageBox.confirm(`删除设备类型「${row.name}」？被产品引用时将拒绝删除。`, '删除确认', { type: 'warning' })
  try {
    await deleteDeviceType(row.id)
    ElMessage.success('已删除')
    tableRef.value?.reload?.()
  } catch (e) {
    /* 409 引用阻断：request 层已提示，保持页面 */
  }
}

onMounted(() => { /* ProTable loader 首查 */ })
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
