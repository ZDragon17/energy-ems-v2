<template>
  <PageContainer>
    <template #title>用户管理</template>
    <template #description>
      {{ isOrg ? '本组织账号与角色分配' : '平台自身账号与角色分配 · 客户的账号在各自客户门户的组织管理中维护，客户管理员忘记密码请在「客户管理」中重置' }}
    </template>
    <template #actions>
      <el-button v-if="canWrite" type="primary" @click="openDialog()">新建用户</el-button>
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
      <el-table-column v-if="!isOrg" label="所属租户" width="130">
        <template #default="{ row }">{{ row.tenantName || '租户 ' + (row.tenantId ?? '--') }}</template>
      </el-table-column>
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
      <el-table-column label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <el-button v-if="canWrite" size="small" link type="primary" @click="openMenus(row)">菜单</el-button>
          <el-button v-if="canWrite" size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
          <el-button v-if="canWrite" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 用户级菜单控制：勾选保存 = 用户专属菜单（覆盖角色并集）；留空/恢复 = 继承角色菜单 -->
    <el-dialog v-model="menuVisible" :title="`菜单控制 - ${menuUsername}`" width="620px">
      <div class="menu-hint">
        菜单按「用户 → 角色 → 菜单分配」继承；在此勾选保存后即为该用户<strong>专属菜单</strong>（覆盖其角色菜单并集）。
        可选项已按租户已开通模块过滤（与模块授权联动）。改完需重新登录生效。
      </div>
      <div class="menu-scope-info">
        当前状态：
        <el-tag v-if="userHasOverride" type="warning" disable-transitions>用户自定义菜单（覆盖角色）</el-tag>
        <el-tag v-else type="info" disable-transitions>继承角色菜单（未单独配置）</el-tag>
        <span class="menu-scope-tip">下方勾选为当前将生效的菜单范围</span>
      </div>
      <el-tree
        ref="menuTreeRef"
        v-loading="menuLoading"
        :data="menuTree"
        :props="{ label: 'name', children: 'children' }"
        node-key="id"
        show-checkbox
        default-expand-all
        class="menu-tree"
      />
      <template #footer>
        <el-button :loading="menusSaving" :disabled="!userHasOverride" @click="onResetMenus()">
          恢复继承角色
        </el-button>
        <span v-if="!userHasOverride" class="menu-reset-hint">（当前已继承角色菜单，无需恢复）</span>
        <el-button @click="menuVisible = false">取消</el-button>
        <el-button type="primary" :loading="menusSaving" @click="onSaveMenus()">保存菜单</el-button>
      </template>
    </el-dialog>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑用户' : '新建用户'"
      :size="480"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="账号">
          <el-input v-model="form.username" :disabled="!!form.id" />
        </el-form-item>
        <el-form-item label="昵称">
          <el-input v-model="form.nickname" />
        </el-form-item>
        <el-form-item v-if="!form.id" label="初始密码">
          <el-input v-model="form.password" type="password" show-password />
        </el-form-item>
        <el-form-item label="角色">
          <!-- 后端 UserSaveReq/UserVO 均走 roleIds（Long 列表），无 role 字符串字段 -->
          <el-select v-model="form.roleIds" multiple placeholder="选择角色" style="width: 100%">
            <el-option v-for="r in roleOptions" :key="r.id" :label="roleLabel(r)" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态" v-if="form.id">
          <el-switch v-model="form.status" :active-value="1" :inactive-value="0" active-text="启用" inactive-text="停用" />
          <div class="status-hint">停用后该账号无法登录（后端 AuthServiceImpl 闸门）。</div>
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtTime } from '@/utils/format'
import { useUserStore } from '@/stores/user'
import request from '@/api/request'
import { listMenuTree, getRoleMenus, getMyMenuTree, type MenuNode } from '@/api/role'

interface UserRow {
  id: number
  username: string
  nickname?: string
  /** 后端 UserVO：手机号已脱敏（138****1234） */
  phone?: string
  email?: string
  /** 后端 UserVO 只带 roleIds，角色名经字典映射 */
  roleIds?: number[]
  /** 用户级菜单覆盖（UserVO 回显）；NULL/空 = 继承角色菜单 */
  menuIds?: number[]
  /** 平台全视角：所属租户（ID + 名称） */
  tenantId?: number
  tenantName?: string
  status?: number
  createTime?: string
  password?: string
}

interface RoleOption {
  id: number
  code: string
  name: string
  /** 平台全视角区分归属：TENANT 角色带租户（PLATFORM 全局为空） */
  tenantId?: number
  tenantName?: string
}

// 用户管理双域复用：/org/users = 租户自服务（服务层按会话租户分流）；/admin|system = 平台全视角
const route = useRoute()
// 写操作门：新建/编辑/删除/菜单分配后端均为 @SaCheckRole(admin)——普通用户隐藏写按钮（所见即所得）
const userStore = useUserStore()
const canWrite = computed(() => userStore.isAdmin)
const isOrg = computed(() => route.path.startsWith('/org'))
const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const saving = ref(false)
const roles = ref<RoleOption[]>([])
const form = reactive<Partial<UserRow>>({ username: '', nickname: '', roleIds: [], password: '' })

onMounted(() => {
  // 角色是提权面、量级极小（个位数）；pageSize 拉大避免超 50 角色时下拉缺项。
  // includeTenantRoles=true：平台用户管理要能给租户用户挂角色（含租户自建），
  // 选择器拿全量、按所编辑用户租户过滤展示（角色管理页默认只看平台全局角色）
  request
    .get<unknown, { records?: RoleOption[] }>((isOrg.value ? '/org' : '/system') + '/roles', { params: { pageNum: 1, pageSize: 500, includeTenantRoles: true } })
    .then((res) => {
      roles.value = res.records ?? []
    })
    .catch(() => { /* 角色字典拉取失败时下拉空态 */ })
})

function isAdminCode(code?: string): boolean {
  return code === 'SUPER_ADMIN' || code === 'admin'
}

/**
 * 角色下拉选项（平台全视角）：编辑既有用户时只给 平台全局角色 + 该用户所属租户的角色——
 * 各租户开通自带的「租户管理员」同名锚点逐条平铺既不可辨认，也没必要看别的租户的。
 * 新建（租户未定）与租户自服务视角展示全部（租户分支由后端按会话租户过滤）。
 */
const roleOptions = computed<RoleOption[]>(() => {
  if (isOrg.value || !form.tenantId) {
    return roles.value
  }
  return roles.value.filter((r) => r.tenantId == null || r.tenantId === form.tenantId)
})

/** 平台视角下 TENANT 角色追加租户名标注，同名「租户管理员」可辨认 */
function roleLabel(r: RoleOption): string {
  return !isOrg.value && r.tenantId != null
    ? `${r.name}（${r.tenantName || '租户 ' + r.tenantId}）`
    : r.name
}

function isAdminRow(row: UserRow): boolean {
  return (row.roleIds ?? []).some((id) => isAdminCode(roles.value.find((r) => r.id === id)?.code))
}

function roleNames(row: UserRow): string {
  const names = (row.roleIds ?? [])
    .map((id) => roles.value.find((r) => r.id === id)?.name)
    .filter((n): n is string => !!n)
  return names.length ? names.join(' / ') : '未分配（菜单继承可见模块全量）'
}

/** 后端 /api/system/users 或 /api/org/users（pageNum/pageSize/username），返回 MP Page（records） */
async function loadUsers(params: { page: number; size: number }) {
  return request.get<unknown, { records?: unknown[]; total: number }>((isOrg.value ? '/org' : '/system') + '/users', {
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
    // status 必须显式重置：Object.assign 是合并，编辑过停用用户后点「新建」会把
    // status=0 带进新账号（payload 显式携带 status，后端非 null 即用 → 新用户被静默停用）
    Object.assign(form, { id: undefined, username: '', nickname: '', roleIds: [], password: '', status: undefined })
  }
  dialogVisible.value = true
}

async function onSave() {
  // 与后端 SysUserServiceImpl 对齐的前置校验：账号必填；新建时初始密码必填（后端"初始密码不能为空"）
  if (!form.username?.trim()) {
    ElMessage.warning('请填写账号')
    return
  }
  if (!form.id && !form.password?.trim()) {
    ElMessage.warning('请填写初始密码')
    return
  }
  // UserSaveReq 契约：roleIds 列表，不收 role 字符串；账号下发前去首尾空白
  const payload = {
    id: form.id,
    username: form.username.trim(),
    nickname: form.nickname,
    password: form.password || undefined,
    status: form.status,
    roleIds: form.roleIds ?? []
  }
  saving.value = true
  try {
    if (form.id) await request.put((isOrg.value ? '/org' : '/system') + `/users/${form.id}`, payload)
    else await request.post((isOrg.value ? '/org' : '/system') + '/users', payload)
  } finally {
    saving.value = false
  }
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: UserRow) {
  await ElMessageBox.confirm(`确认删除用户「${row.username}」？`, '提示', { type: 'warning' })
  await request.delete((isOrg.value ? '/org' : '/system') + `/users/${row.id}`)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}

// ---- 菜单控制：用户→角色→角色菜单分配；勾选保存 = 用户级覆盖，空/恢复 = 继承角色 ----
const menuVisible = ref(false)
const menuLoading = ref(false)
const menusSaving = ref(false)
const menuUsername = ref('')
const menuUserId = ref<number>()
/** 用户是否已设置自定义菜单覆盖（false = 当前继承角色） */
const userHasOverride = ref(false)
const menuTree = ref<MenuNode[]>([])
const menuTreeRef = ref<InstanceType<typeof import('element-plus')['ElTree']>>()

async function openMenus(row: UserRow) {
  menuUserId.value = row.id
  menuUsername.value = row.nickname || row.username
  menuVisible.value = true
  menuLoading.value = true
  try {
    // 租户侧用「当前用户可见菜单树」（服务端已按租户已开通模块剪枝）→ 与模块授权联动；
    // 平台侧用全量菜单树
    menuTree.value = (isOrg.value ? await getMyMenuTree() : await listMenuTree()) || []
    // 回显：用户自定义菜单优先；未设置（继承角色）时按角色并集预勾选作为建议值
    const override = row.menuIds ?? []
    userHasOverride.value = override.length > 0
    const checked = new Set<number>(override)
    if (!userHasOverride.value) {
      for (const rid of row.roleIds ?? []) {
        const ids = (await getRoleMenus(rid, isOrg.value)) || []
        ids.forEach((id) => checked.add(id))
      }
    }
    await nextTick()
    // 只勾叶子：父节点由 el-tree 联动推导，与角色分配一致（父节点存库仅作回显）
    const leafIds = collectLeafIds(menuTree.value, checked)
    menuTreeRef.value?.setCheckedKeys(leafIds, false)
  } finally {
    menuLoading.value = false
  }
}

/** 收集「勾选集合中且是叶子节点」的 id；父节点勾选由子节点全选联动恢复 */
function collectLeafIds(nodes: MenuNode[], checked: Set<number>): number[] {
  const result: number[] = []
  for (const n of nodes) {
    if (n.children?.length) {
      result.push(...collectLeafIds(n.children, checked))
    } else if (checked.has(n.id)) {
      result.push(n.id)
    }
  }
  return result
}

async function onSaveMenus() {
  if (menuUserId.value == null) return
  // 全量覆盖语义：勾选叶子 + 半选/全选父节点一起提交（空勾选 = 清空覆盖、恢复继承角色）
  const checked = (menuTreeRef.value?.getCheckedKeys(false) as number[]) ?? []
  const half = (menuTreeRef.value?.getHalfCheckedKeys() as number[]) ?? []
  const menuIds = [...checked, ...half]
  menusSaving.value = true
  try {
    await request.put((isOrg.value ? '/org' : '/system') + `/users/${menuUserId.value}/menus`, { menuIds })
    ElMessage.success(menuIds.length ? '已保存为用户专属菜单；重新登录后生效' : '已清空，用户恢复继承角色菜单')
    menuVisible.value = false
    tableRef.value?.reload()
  } finally {
    menusSaving.value = false
  }
}

async function onResetMenus() {
  if (menuUserId.value == null) return
  menusSaving.value = true
  try {
    await request.put((isOrg.value ? '/org' : '/system') + `/users/${menuUserId.value}/menus`, { menuIds: [] })
    ElMessage.success('已恢复继承角色菜单；重新登录后生效')
    menuVisible.value = false
    tableRef.value?.reload()
  } finally {
    menusSaving.value = false
  }
}
</script>

<style scoped>
.menu-hint {
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.6;
  margin-bottom: 8px;
}
.menu-hint strong {
  color: var(--el-color-warning);
  font-weight: 600;
}
.menu-scope-info {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: 13px;
}
.menu-scope-tip {
  color: var(--text-secondary);
  font-size: 12px;
}
.menu-reset-hint {
  color: var(--text-secondary);
  font-size: 12px;
}
/* 菜单控制树：可勾选，滚动展示 */
.menu-tree {
  border: 1px solid var(--border-base);
  border-radius: var(--radius-control);
  padding: 8px;
  max-height: 420px;
  overflow: auto;
}
.status-hint {
  color: var(--text-tertiary);
  font-size: 12px;
  margin-top: 4px;
}
</style>
