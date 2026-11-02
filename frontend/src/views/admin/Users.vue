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
      <el-table-column prop="phone" label="手机号" width="140">
        <template #default="{ row }">{{ row.phone || '--' }}</template>
      </el-table-column>
      <el-table-column prop="email" label="邮箱" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.email || '--' }}</template>
      </el-table-column>
      <el-table-column label="角色" min-width="140">
        <template #default="{ row }">
          <el-tag :type="isAdminRow(row) ? 'danger' : 'info'" disable-transitions>
            {{ roleNames(row) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="createTime" label="创建时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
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
          <!-- 后端 UserSaveReq/UserVO 均走 roleIds（Long 列表），无 role 字符串字段 -->
          <el-select v-model="form.roleIds" multiple placeholder="选择角色" style="width: 100%">
            <el-option v-for="r in roles" :key="r.id" :label="r.name" :value="r.id" />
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
import { fmtTime } from '@/utils/format'
import request from '@/api/request'

interface UserRow {
  id: number
  username: string
  nickname?: string
  /** 后端 UserVO：手机号已脱敏（138****1234） */
  phone?: string
  email?: string
  /** 后端 UserVO 只带 roleIds，角色名经字典映射 */
  roleIds?: number[]
  status?: number
  createTime?: string
  password?: string
}

interface RoleOption {
  id: number
  code: string
  name: string
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const roles = ref<RoleOption[]>([])
const form = reactive<Partial<UserRow>>({ username: '', nickname: '', roleIds: [], password: '' })

onMounted(() => {
  // 角色是提权面、量级极小（个位数）；pageSize 拉大避免超 50 角色时下拉缺项
  request
    .get<unknown, { records?: RoleOption[] }>('/system/roles', { params: { pageNum: 1, pageSize: 500 } })
    .then((res) => {
      roles.value = res.records ?? []
    })
    .catch(() => { /* 角色字典拉取失败时下拉空态 */ })
})

function isAdminCode(code?: string): boolean {
  return code === 'SUPER_ADMIN' || code === 'admin'
}

function isAdminRow(row: UserRow): boolean {
  return (row.roleIds ?? []).some((id) => isAdminCode(roles.value.find((r) => r.id === id)?.code))
}

function roleNames(row: UserRow): string {
  const names = (row.roleIds ?? [])
    .map((id) => roles.value.find((r) => r.id === id)?.name)
    .filter((n): n is string => !!n)
  return names.length ? names.join(' / ') : '未分配'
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
    Object.assign(form, { id: undefined, username: '', nickname: '', roleIds: [], password: '' })
  }
  dialogVisible.value = true
}

async function onSave() {
  // UserSaveReq 契约：roleIds 列表，不收 role 字符串
  const payload = {
    id: form.id,
    username: form.username,
    nickname: form.nickname,
    password: form.password || undefined,
    status: form.status,
    roleIds: form.roleIds ?? []
  }
  if (form.id) await request.put(`/system/users/${form.id}`, payload)
  else await request.post('/system/users', payload)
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
