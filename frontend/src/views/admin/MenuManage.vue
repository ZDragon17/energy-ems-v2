<template>
  <div class="menu-manage">
    <div class="toolbar">
      <el-button type="primary" @click="openCreate(null)">新增菜单</el-button>
      <el-button @click="load">刷新</el-button>
      <span class="hint">新增/编辑 C 菜单时，路由路径必须已登记到功能模块（ModuleCatalog），否则保存会被拒绝。</span>
    </div>

    <el-tree
      :data="tree"
      :props="{ label: 'name', children: 'children' }"
      node-key="id"
      default-expand-all
      :expand-on-click-node="false"
      class="menu-tree"
    >
      <template #default="{ data }">
        <div class="node-row">
          <span class="node-label">
            <el-icon v-if="data.icon" class="node-icon"><component :is="data.icon" /></el-icon>
            {{ data.name }}
            <el-tag :type="typeTag(data.type)" size="small">{{ typeText(data.type) }}</el-tag>
            <span v-if="data.path" class="node-path">{{ data.path }}</span>
            <span v-if="data.perm" class="node-perm">{{ data.perm }}</span>
          </span>
          <span class="node-ops" @click.stop>
            <el-button link type="primary" size="small" @click="openCreate(data)">新增子菜单</el-button>
            <el-button link type="primary" size="small" @click="openEdit(data)">编辑</el-button>
            <el-button link type="danger" size="small" @click="onDelete(data)">删除</el-button>
          </span>
        </div>
      </template>
    </el-tree>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑菜单' : '新增菜单'" width="540px" append-to-body>
      <el-form label-width="90px">
        <el-form-item label="菜单名称">
          <el-input v-model="form.name" maxlength="20" placeholder="显示名称" />
        </el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="form.type">
            <el-radio value="M">目录</el-radio>
            <el-radio value="C">菜单</el-radio>
            <el-radio value="F">按钮</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="父级">
          <el-tree-select
            v-model="form.parentId"
            :data="parentOptions"
            :props="{ label: 'name', value: 'id', children: 'children' }"
            check-strictly
            default-expand-all
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item v-if="form.type !== 'F'" label="路由路径">
          <el-input v-model="form.path" placeholder="/xxx（C 菜单必填且须已登记功能模块）" />
        </el-form-item>
        <el-form-item v-if="form.type === 'C'" label="组件">
          <el-input v-model="form.component" placeholder="视图组件路径，如 views/admin/Users.vue（可空）" />
        </el-form-item>
        <el-form-item v-if="form.type === 'F'" label="权限标识">
          <el-input v-model="form.perm" placeholder="如 system:user:add（可空）" />
        </el-form-item>
        <el-form-item label="图标">
          <el-input v-model="form.icon" placeholder="Element Plus 图标名，如 User（可空）" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="form.sort" :min="0" :max="999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createMenu, deleteMenu, getMenuTree, updateMenu, type MenuItem } from '@/api/menu'

const tree = ref<MenuItem[]>([])
const dialogVisible = ref(false)
const submitting = ref(false)
const editing = ref(false)
const editingId = ref<number | null>(null)

const form = reactive<Partial<MenuItem>>({
  name: '',
  type: 'C',
  parentId: 0,
  path: '',
  component: '',
  perm: '',
  icon: '',
  sort: 0
})

const typeText = (t?: string) => (t === 'M' ? '目录' : t === 'C' ? '菜单' : '按钮')
const typeTag = (t?: string) => (t === 'M' ? 'warning' : t === 'C' ? 'success' : 'info')

/** 父级候选：树平铺为 [{id,name,children}]，0 表示顶级（不做节点，仅表单选项） */
const parentOptions = computed(() => {
  const roots = [{ id: 0, name: '顶级菜单（无父级）', children: [] as any[] }]
  const walk = (nodes: MenuItem[], target: any[]) => {
    for (const n of nodes) {
      const item = { id: n.id, name: n.name, disabled: editing.value && n.id === editingId.value, children: [] as any[] }
      target.push(item)
      if (n.children?.length) walk(n.children, item.children)
    }
  }
  walk(tree.value, roots[0].children)
  return roots
})

async function load() {
  tree.value = (await getMenuTree()) || []
}

function resetForm() {
  form.name = ''
  form.type = 'C'
  form.parentId = 0
  form.path = ''
  form.component = ''
  form.perm = ''
  form.icon = ''
  form.sort = 0
}

function openCreate(parent: MenuItem | null) {
  editing.value = false
  editingId.value = null
  resetForm()
  if (parent) {
    form.parentId = parent.id
    form.type = parent.type === 'M' ? 'C' : 'F'
  }
  dialogVisible.value = true
}

function openEdit(node: MenuItem) {
  editing.value = true
  editingId.value = node.id
  Object.assign(form, {
    name: node.name,
    type: node.type,
    parentId: node.parentId ?? 0,
    path: node.path || '',
    component: node.component || '',
    perm: node.perm || '',
    icon: node.icon || '',
    sort: node.sort ?? 0
  })
  dialogVisible.value = true
}

async function submit() {
  if (!form.name) {
    ElMessage.warning('请填写菜单名称')
    return
  }
  if (form.type === 'C' && !form.path) {
    ElMessage.warning('C 菜单必须填写路由路径')
    return
  }
  if (form.parentId === 0) {
    form.parentId = undefined
  }
  submitting.value = true
  try {
    if (editing.value) {
      await updateMenu(editingId.value!, form)
    } else {
      await createMenu(form)
    }
    ElMessage.success('已保存')
    dialogVisible.value = false
    await load()
  } catch (e: any) {
    ElMessage.error(e?.message || '保存失败')
  } finally {
    submitting.value = false
  }
}

async function onDelete(node: MenuItem) {
  try {
    await ElMessageBox.confirm(`确认删除菜单「${node.name}」？有子菜单时会被拒绝；删除会同时清理角色-菜单关联。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteMenu(node.id)
    ElMessage.success('已删除')
    await load()
  } catch (e: any) {
    ElMessage.error(e?.message || '删除失败')
  }
}

onMounted(load)
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.hint {
  color: var(--text-secondary);
  font-size: 12px;
}
.menu-tree {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-control);
  padding: 8px;
}
.node-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding-right: 8px;
}
.node-label {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}
.node-icon {
  color: var(--brand-600);
}
.node-path,
.node-perm {
  color: var(--text-secondary);
  font-size: 12px;
  font-family: ui-monospace, monospace;
}
.node-ops {
  visibility: hidden;
  display: inline-flex;
  gap: 4px;
}
.node-row:hover .node-ops {
  visibility: visible;
}
</style>
