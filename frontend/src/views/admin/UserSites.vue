<template>
  <PageContainer>
    <template #title>用户站点绑定</template>
    <template #description>控制用户可见的站点数据范围（全量覆盖式绑定）</template>

    <div class="us-card">
      <el-form :inline="true" class="us-toolbar">
        <el-form-item label="选择用户" required>
          <el-select
            v-model="userId"
            filterable
            placeholder="选择用户"
            style="width: 240px"
            @change="loadBindings"
          >
            <el-option
              v-for="u in users"
              :key="u.id"
              :label="u.nickname ? `${u.nickname}（${u.username}）` : u.username"
              :value="u.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="userId" label="添加站点">
          <el-select v-model="addSiteId" filterable placeholder="选择未绑定的站点" style="width: 240px">
            <el-option v-for="s in unboundSites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="userId">
          <el-button type="primary" :disabled="addSiteId == null" :loading="binding" @click="onAdd">添加</el-button>
        </el-form-item>
      </el-form>

      <el-table v-if="userId" v-loading="loading" :data="boundSites" border stripe>
        <el-table-column prop="id" label="站点ID" width="90" />
        <el-table-column prop="name" label="站点名称" min-width="170" />
        <el-table-column prop="address" label="地址" min-width="200" show-overflow-tooltip />
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="danger" :loading="binding" @click="onRemove(row)">移除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :image-size="64" description="该用户暂无可见站点" />
        </template>
      </el-table>
      <el-empty v-else :description="users.length ? '请先选择用户' : '暂无可选用户，请先在用户管理中创建'"
        :image-size="80">
        <el-button v-if="!users.length" type="primary" @click="$router.push(isOrg ? '/org/users' : '/admin/users')">去创建用户</el-button>
      </el-empty>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import request from '@/api/request'
import { getUserSiteIds, bindUserSites } from '@/api/userSite'
import { listSites, type Site } from '@/api/site'

interface UserOption {
  id: number
  username: string
  nickname?: string
}

// 用户-站点绑定双域复用：/org/user-sites = 租户自服务（用户下拉走 org 域，服务层按会话租户分流）；
// /system/user-sites = 平台全视角（逃生舱路由，菜单已收敛）
const route = useRoute()
const isOrg = computed(() => route.path.startsWith('/org'))

const users = ref<UserOption[]>([])
const userId = ref<number>()
const allSites = ref<Site[]>([])
const boundIds = ref<number[]>([])
const loading = ref(false)
const binding = ref(false)
const addSiteId = ref<number>()

onMounted(() => {
  request
    .get<unknown, { records?: UserOption[] }>((isOrg.value ? '/org' : '/system') + '/users', { params: { pageNum: 1, pageSize: 200 } })
    .then((res) => {
      users.value = res.records ?? []
    })
    .catch(() => { /* 用户列表失败下拉空态 */ })
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      allSites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点列表失败时仅显示已绑 ID */ })
})

const boundSites = computed(() =>
  allSites.value.filter((s) => boundIds.value.includes(s.id))
)

const unboundSites = computed(() =>
  allSites.value.filter((s) => !boundIds.value.includes(s.id))
)

async function loadBindings() {
  if (!userId.value) return
  addSiteId.value = undefined
  loading.value = true
  try {
    boundIds.value = (await getUserSiteIds(userId.value)) || []
  } finally {
    loading.value = false
  }
}

/** 后端为全量覆盖式绑定（POST siteIds），添加/移除都通过重绑实现 */
async function rebind(ids: number[]) {
  if (!userId.value) return
  binding.value = true
  try {
    await bindUserSites(userId.value, ids)
    boundIds.value = ids
    ElMessage.success('绑定已更新')
  } finally {
    binding.value = false
  }
}

async function onAdd() {
  if (addSiteId.value == null || !userId.value) return
  const add = addSiteId.value
  const addName = unboundSites.value.find((s) => s.id === add)?.name ?? `站点#${add}`
  // 全量覆盖式绑定确认：提醒本次保存将整体重绑该用户站点集合（第三轮走查 D1）
  await ElMessageBox.confirm(
    `将新增站点「${addName}」并重绑该用户站点集合（当前已绑定 ${boundIds.value.length} 个，保存后合计 ${boundIds.value.length + 1} 个）。继续？`,
    '全量覆盖式绑定确认', { type: 'info', confirmButtonText: '确认绑定', cancelButtonText: '取消' })
  await rebind([...boundIds.value, add])
  addSiteId.value = undefined
}

async function onRemove(row: Site) {
  await ElMessageBox.confirm(`确认移除用户对站点「${row.name}」的访问？`, '提示', { type: 'warning' })
  await rebind(boundIds.value.filter((id) => id !== row.id))
}
</script>

<style scoped>
.us-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px;
}
.us-toolbar {
  margin-bottom: 12px;
}
</style>
