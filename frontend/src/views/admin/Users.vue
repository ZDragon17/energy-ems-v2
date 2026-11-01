<template>
  <PageContainer>
    <template #title>用户管理</template>
    <template #description>平台账号与角色分配</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建用户</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadUsers">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="搜索用户名"
          clearable
          style="width: 240px"
          @change="refresh"
        />
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="username" label="账号" width="150" />
      <el-table-column prop="nickname" label="昵称" width="150" />
      <el-table-column label="角色" width="110">
        <template #default="{ row }">
          <el-tag :type="isAdminRole(row.role) ? 'danger' : 'info'" disable-transitions>
            {{ isAdminRole(row.role) ? '管理员' : '普通用户' }}
          </el-tag>
        </template>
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

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑用户' : '新建用户'" width="480px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="账号">
          <el-input v-model="form.username" :disabled="!!form.id" />
        </el-form-item>
        <el-form-item label="昵称">
          <el-input v-model="form.nickname" />
        </el-form-item>
        <el-form-item v-if="!form.id" label="密码">
          <el-input v-model="form.password" type="password" show-password />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="form.role">
            <el-option label="管理员" value="admin" />
            <el-option label="普通用户" value="user" />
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
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import request from '@/api/request'

interface UserRow {
  id: number
  username: string
  nickname?: string
  role: string
  status?: string
  password?: string
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const form = reactive<Partial<UserRow>>({ username: '', nickname: '', role: 'user', password: '' })

/** 角色值兼容：后端返回 SUPER_ADMIN / admin 两种管理员写法 */
function isAdminRole(role?: string): boolean {
  return role === 'admin' || role === 'SUPER_ADMIN'
}

/** 后端 /api/system/users（pageNum/pageSize/username），返回 MP Page（records） */
async function loadUsers(params: { page: number; size: number }) {
  return request.get<unknown, { records?: unknown[]; total: number }>('/system/users', {
    params: {
      pageNum: params.page,
      pageSize: params.size,
      username: keyword.value || undefined
    }
  })
}

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: UserRow) {
  if (row) {
    Object.assign(form, row, { password: '' })
  } else {
    Object.assign(form, { id: undefined, username: '', nickname: '', role: 'user', password: '' })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (form.id) await request.put(`/system/users/${form.id}`, form)
  else await request.post('/system/users', form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: UserRow) {
  await ElMessageBox.confirm(`确认删除用户「${row.username}」？`, '提示', { type: 'warning' })
  await request.delete(`/system/users/${row.id}`)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>
