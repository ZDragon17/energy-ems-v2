<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>用户管理</span>
        <el-button type="primary" @click="openDialog()">新建用户</el-button>
      </div>
    </template>

    <el-input
      v-model="keyword"
      placeholder="搜索用户名"
      clearable
      style="width: 240px; margin-bottom: 12px"
      @change="onSearch"
    />

    <el-table :data="list" v-loading="loading" border>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="username" label="账号" width="160" />
      <el-table-column prop="nickname" label="昵称" width="160" />
      <el-table-column prop="role" label="角色" width="120">
        <template #default="{ row }">
          <el-tag :type="row.role === 'admin' ? 'danger' : 'info'">
            {{ row.role === 'admin' ? '管理员' : '普通用户' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="100" />
      <el-table-column label="操作" width="180">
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
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '@/api/request'

interface UserRow {
  id: number
  username: string
  nickname?: string
  role: string
  status?: string
  password?: string
}

const list = ref<UserRow[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const keyword = ref('')
const loading = ref(false)
const dialogVisible = ref(false)
const form = reactive<Partial<UserRow>>({ username: '', nickname: '', role: 'user', password: '' })

async function loadData() {
  loading.value = true
  try {
    // 后端实际路由 /api/system/users（pageNum/pageSize/username 参数），返回 MP Page（records）
    const r = await request.get<unknown, { records?: UserRow[]; list?: UserRow[]; total: number }>('/system/users', {
      params: { pageNum: page.value, pageSize: pageSize.value, username: keyword.value || undefined }
    })
    list.value = r.records || r.list || []
    total.value = r.total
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
  loadData()
}

async function onDelete(row: UserRow) {
  await ElMessageBox.confirm(`确认删除用户「${row.username}」？`, '提示', { type: 'warning' })
  await request.delete(`/system/users/${row.id}`)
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
