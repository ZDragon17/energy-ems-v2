<template>
  <PageContainer>
    <template #title>角色管理</template>
    <template #description>
      角色维护与菜单权限分配 · 写操作仅超级管理员
      <template v-if="!isOrg">
        · 此处仅展示平台全局角色；各租户的角色（含开通自带的「租户管理员」与客户自建角色）都在各自客户门户的组织管理中维护
      </template>
    </template>
    <template #actions>
      <el-button v-if="canWrite" type="primary" @click="openDialog()">新建角色</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadRoles">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="搜索角色名称"
          clearable
          style="width: 220px"
          @change="refresh"
        />
        <el-alert
          v-if="!canWrite"
          title="当前账号为租户管理员：仅可查看角色与菜单分配，创建/编辑/删除/分配菜单需超级管理员"
          type="info"
          :closable="false"
          show-icon
          style="margin-left: 12px; padding: 4px 12px"
        />
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column v-if="!isOrg" label="所属租户" width="130">
        <template #default="{ row }">{{ row.tenantName || '租户 ' + (row.tenantId ?? '--') }}</template>
      </el-table-column>
      <el-table-column prop="code" label="编码" width="180">
        <template #default="{ row }">
          <el-tag :type="row.code === 'SUPER_ADMIN' ? 'danger' : 'info'" disable-transitions>
            {{ row.code }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="name" label="名称" width="160" />
      <el-table-column prop="remark" label="备注" min-width="200" show-overflow-tooltip />      <el-table-column prop="createTime" label="创建时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <template v-if="isProtected(row)">
            <!-- 内置保留角色（平台/开通流程管理），操作置灰并说明原因（第三轮走查 D2） -->
            <span class="protected-tip">内置保留角色（由平台管理，不可在此操作）</span>
          </template>
          <template v-else>
            <el-button size="small" link type="primary" :disabled="!canWrite" @click="openMenus(row)">分配菜单</el-button>
            <el-button size="small" link type="primary" :disabled="!canWrite" @click="openDialog(row)">编辑</el-button>
            <el-button size="small" link type="danger" :disabled="!canWrite" @click="onDelete(row)">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </ProTable>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑角色' : '新建角色'"
      :size="460"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="编码" required>
          <el-input v-model="form.code" placeholder="如 operator / viewer" :disabled="!!form.id" />
          <div class="form-tip">编码创建后不可改（角色绑定以 code 落库）</div>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
    </FormDrawer>

    <FormDrawer
      v-model="menusVisible"
      :title="`分配菜单 - ${menusRoleName}`"
      :size="480"
      :loading="menusSaving"
      confirm-text="保存"
      @submit="onSaveMenus"
    >
      <el-tree
        ref="treeRef"
        v-loading="menusLoading"
        :data="menuTree"
        node-key="id"
        show-checkbox
        default-expand-all
        :props="{ label: 'name', children: 'children' }"
      >
        <template #default="{ data }">
          <span class="tree-node">
            {{ data.name }}
            <el-tag size="small" :type="typeTag(data.type)" disable-transitions class="tree-type">
              {{ TYPE_LABELS[data.type] ?? data.type }}
            </el-tag>
            <span v-if="data.perm" class="tree-perm">{{ data.perm }}</span>
          </span>
        </template>
      </el-tree>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { ElTree } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtTime } from '@/utils/format'
import {
  listRoles,
  createRole,
  updateRole,
  deleteRole,
  listMenuTree,
  getMyMenuTree,
  getRoleMenus,
  assignRoleMenus,
  type RoleRow,
  type MenuNode
} from '@/api/role'
import { useUserStore } from '@/stores/user'

const TYPE_LABELS: Record<string, string> = { M: '目录', C: '菜单', F: '按钮' }
function typeTag(type: string): 'warning' | 'primary' | 'info' {
  return type === 'M' ? 'warning' : type === 'C' ? 'primary' : 'info'
}

// 角色管理双域复用：/org/roles = 租户自服务（租户管理员可读写，服务层按会话租户分流）；
// /system/roles = 平台全视角（写操作仅 SUPER_ADMIN，SystemRoleController）
const route = useRoute()
const isOrg = computed(() => route.path.startsWith('/org'))
const userStore = useUserStore()
// rawRoles 存的是登录响应原值（SUPER_ADMIN/admin/自定义 code）
const isSuperAdmin = computed(() => userStore.isSuperAdmin)
// 可写判定：平台域仅超管；租户自服务域租户管理员（admin 角色）可写
const canWrite = computed(() => isSuperAdmin.value || (isOrg.value && userStore.isAdmin))
// 内置保留码角色（SUPER_ADMIN 平台全局 / admin 租户管理员锚点）由平台或开通流程管理，
// 任意视角均不可在此改删/分配菜单（第三轮走查 D2：全视角显示内置说明并禁用操作）
const isProtected = (row: RoleRow) =>
  row.code === 'SUPER_ADMIN' || row.code === 'admin'

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive<Partial<RoleRow>>({ code: '', name: '', remark: '' })

async function loadRoles(params: { page: number; size: number }) {
  return listRoles({
    pageNum: params.page,
    pageSize: params.size,
    name: keyword.value || undefined
  }, isOrg.value)
}

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: RoleRow) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, { id: undefined, code: '', name: '', remark: '' })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (!form.code?.trim() || !form.name?.trim()) {
    ElMessage.warning('请填写角色编码与名称')
    return
  }
  const payload = { code: form.code.trim(), name: form.name.trim(), remark: form.remark }
  saving.value = true
  try {
    if (form.id) await updateRole(form.id, payload, isOrg.value)
    else await createRole(payload, isOrg.value)
  } finally {
    saving.value = false
  }
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: RoleRow) {
  await ElMessageBox.confirm(
    `确认删除角色「${row.name}」？已绑定该角色的用户会同时失去其菜单权限。`,
    '提示',
    { type: 'warning' }
  )
  await deleteRole(row.id, isOrg.value)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}

// ---- 菜单分配 ----
const menusVisible = ref(false)
const menusLoading = ref(false)
const menusSaving = ref(false)
const menusRoleName = ref('')
const assignRoleId = ref<number>()
const menuTree = ref<MenuNode[]>([])
const treeRef = ref<InstanceType<typeof ElTree>>()

async function openMenus(row: RoleRow) {
  assignRoleId.value = row.id
  menusRoleName.value = row.name
  menusVisible.value = true
  menusLoading.value = true
  try {
    // 树与已选并行拉取；树空（sys_menu 未初始化）时如实展示空树。
    // 租户自服务域用「当前用户可见菜单树」（租户只能把已开通模块的菜单分配给角色）
    const [tree, checked] = await Promise.all([
      isOrg.value ? getMyMenuTree() : listMenuTree(),
      getRoleMenus(row.id, isOrg.value)
    ])
    menuTree.value = tree ?? []
    // 只勾叶子：父节点由 el-tree 联动推导，直接 setChecked 全量会把父节点也存进 role_menu 造成脏数据
    const leafIds = collectLeafIds(menuTree.value, new Set(checked ?? []))
    treeRef.value?.setCheckedKeys(leafIds, false)
  } finally {
    menusLoading.value = false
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
  if (assignRoleId.value == null) return
  // 全量覆盖语义：勾选叶子 + 半选/全选父节点一起提交，保持 role_menu 完整
  const checked = treeRef.value?.getCheckedKeys(false) as number[]
  const half = treeRef.value?.getHalfCheckedKeys() as number[]
  const menuIds = [...(checked ?? []), ...(half ?? [])]
  menusSaving.value = true
  try {
    await assignRoleMenus(assignRoleId.value, menuIds, isOrg.value)
    ElMessage.success('菜单已更新；对已登录用户需重新登录后生效')
    menusVisible.value = false
  } finally {
    menusSaving.value = false
  }
}
</script>

<style scoped>
.form-tip {
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.4;
  margin-top: 2px;
}
.protected-tip {
  font-size: 12px;
  color: var(--text-secondary);
}
.tree-node {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.tree-type {
  transform: scale(0.85);
}
.tree-perm {
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
