<template>
  <PageContainer>
    <template #title>客户管理</template>
    <template #description>客户开通 / 功能模块授权 / 客户白标配置</template>

    <el-card shadow="never">
      <div class="toolbar">
        <el-button type="primary" @click="createVisible = true">
          <el-icon style="margin-right: 4px"><Plus /></el-icon>开通客户
        </el-button>
        <span class="toolbar-tip">免费模块随开通默认提供；付费模块在开通向导或模块抽屉中授予</span>
      </div>

      <el-table :data="tenants" style="margin-top: 12px" v-loading="loading" empty-text="暂无客户">
        <el-table-column prop="name" label="客户" min-width="140" show-overflow-tooltip />
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="contact" label="联系人" width="110">
          <template #default="{ row }">{{ row.contact ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="adminUsername" label="管理员" width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.adminUsername ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="siteCount" label="站点数" width="80" />
        <el-table-column label="功能模块" min-width="150">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="openDrawer(row)">
              <el-tag size="small" type="info" effect="plain">
                已开通 {{ row.moduleCount }}/{{ catalogCount }}
              </el-tag>
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="whiteLabelName" label="白标" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.whiteLabelName ?? '默认品牌' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="310" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openDrawer(row)">模块</el-button>
            <el-button size="small" text type="primary" @click="openWhiteLabel(row)">白标</el-button>
            <!-- 客户账号归客户门户维护；平台仅在客户忘记密码时代为重置管理员密码 -->
            <el-button
              v-if="row.adminUsername"
              size="small"
              text
              type="primary"
              @click="resetAdminPwd(row)"
            >重置密码</el-button>
            <el-button size="small" text @click="viewSite(row)">查看站点</el-button>
            <!-- 停用/启用（R34 实测：后端 PUT status 能力在、前端无入口） -->
            <el-button
              v-if="row.id !== 1"
              size="small"
              text
              :type="row.status === 0 ? 'success' : 'danger'"
              @click="toggleTenant(row)"
            >{{ row.status === 0 ? '启用' : '停用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 开通客户向导 -->
    <el-dialog v-model="createVisible" title="开通客户" width="680px" append-to-body destroy-on-close>
      <el-form :model="form" label-width="100px" size="default">
        <el-divider content-position="left">客户信息</el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="客户名称" required>
              <el-input v-model="form.name" placeholder="如：深圳某制造企业" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="联系人">
              <el-input v-model="form.contact" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="联系电话">
          <el-input v-model="form.phone" style="width: 50%" />
        </el-form-item>

        <el-divider content-position="left">管理员账号</el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="登录名" required>
              <el-input v-model="form.username" placeholder="客户管理员登录名" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="昵称">
              <el-input v-model="form.nickname" placeholder="默认同登录名" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="初始密码" required>
          <el-input v-model="form.password" type="password" show-password placeholder="至少 6 位" style="width: 50%" />
        </el-form-item>

        <el-divider content-position="left">功能模块</el-divider>
        <div class="module-pick">
          <div v-for="g in groups" :key="g" class="mod-group">
            <div class="group-title">
              {{ g }}
              <span v-if="g === '平台管理'" class="platform-hint">平台面 · 随租户预置</span>
            </div>
            <el-checkbox
              v-for="m in grouped(g)"
              :key="m.code"
              :model-value="isDefaultGranted(m) ? true : undefined"
              :disabled="isDefaultGranted(m)"
              @change="(v: boolean) => onModuleToggle(m, v)"
            >
              {{ m.name }}
              <span v-if="m.tier === 'PREMIUM'" class="premium-hint">付费</span>
            </el-checkbox>
          </div>
          <el-form-item label="付费到期日" style="margin-top: 10px">
            <el-date-picker v-model="form.expiry" value-format="YYYY-MM-DD" placeholder="统一到期日（空=永久开通）" style="width: 220px" />
          </el-form-item>
        </div>

        <el-divider content-position="left">客户白标</el-divider>
        <el-form-item label="系统名称">
          <el-input v-model="form.wlSystemName" placeholder="默认取客户名称" />
        </el-form-item>
        <el-form-item label="Logo URL">
          <el-input v-model="form.wlLogoUrl" placeholder="默认 /logo.png（源枢默认）" />
        </el-form-item>
        <el-form-item label="登录背景">
          <el-input v-model="form.wlLoginBgUrl" placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">开通</el-button>
      </template>
    </el-dialog>

    <!-- 白标配置对话框 -->
    <el-dialog v-model="wlVisible" title="配置客户白标" width="520px" append-to-body destroy-on-close>
      <el-form :model="wlForm" label-width="100px">
        <el-form-item label="系统名称" required>
          <el-input v-model="wlForm.systemName" />
        </el-form-item>
        <el-form-item label="Logo URL">
          <el-input v-model="wlForm.logoUrl" placeholder="/logo.png" />
        </el-form-item>
        <el-form-item label="登录背景">
          <el-input v-model="wlForm.loginBgUrl" placeholder="可选" />
        </el-form-item>
        <el-form-item label="Favicon">
          <el-input v-model="wlForm.faviconUrl" placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="wlVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingWl" @click="submitWhiteLabel">保存</el-button>
      </template>
    </el-dialog>

    <!-- 功能模块抽屉（查看/开通/续费/吊销） -->
    <ModuleDrawer
      v-model="drawerVisible"
      :tenant-id="drawerTenantId"
      :tenant-name="drawerTenantName"
      @changed="load"
    />
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ModuleDrawer from '@/views/platform/components/ModuleDrawer.vue'
import { getTenants, createTenant, updateTenant, updateTenantWhiteLabel, getTenantWhiteLabel, resetTenantAdminPassword, type TenantVO } from '@/api/tenant'
import { getLicenseCatalog, groupOf, type ModuleDef } from '@/api/license'

// R84 实测：后端 WhiteLabelUpdateReq 对 URL 字段无格式校验，垃圾值原样入库并被
// <img>/favicon 引用（破图 + 控制台报错）。前端侧择一兜底：http(s) 绝对地址或站内 / 相对路径。
const BRAND_URL_RE = /^(https?:\/\/\S+|\/\S+)$/
/** 返回第一个格式非法的品牌 URL 字段名；全部合法（含空值）返回 null */
function badBrandUrl(...values: string[]): string | null {
  for (const v of values) {
    const t = v.trim()
    if (t && !BRAND_URL_RE.test(t)) return t
  }
  return null
}

const router = useRouter()
const tenants = ref<TenantVO[]>([])
const loading = ref(false)
const catalogCount = ref(16)
const catalog = ref<ModuleDef[]>([])

const createVisible = ref(false)
const creating = ref(false)
const form = reactive({
  name: '', contact: '', phone: '',
  username: '', nickname: '', password: '',
  /** 勾选的付费模块码 */
  modules: [] as string[],
  expiry: '',
  wlSystemName: '', wlLogoUrl: '/logo.png', wlLoginBgUrl: '', wlFaviconUrl: '',
})

const wlVisible = ref(false)
const savingWl = ref(false)
const wlTarget = ref<TenantVO | null>(null)
const wlForm = reactive({ systemName: '', logoUrl: '', loginBgUrl: '', faviconUrl: '' })

const drawerVisible = ref(false)
const drawerTenantId = ref(0)
const drawerTenantName = ref('')

/** 免费模块（随租户默认开通，勾选区锁定展示）；admin=平台管理面，客户不可见但随租户预置 */
const DEFAULT_GRANTED = new Set(['dashboard', 'alert', 'asset', 'admin', 'energy'])
function isDefaultGranted(m: ModuleDef): boolean {
  return DEFAULT_GRANTED.has(m.code)
}

const groups = computed(() => {
  const seen: string[] = []
  for (const d of catalog.value) {
    const g = groupOf(d.code, d.group)
    if (!seen.includes(g)) seen.push(g)
  }
  return seen
})

function grouped(g: string): ModuleDef[] {
  return catalog.value.filter((d) => groupOf(d.code, d.group) === g)
}

function onModuleToggle(m: ModuleDef, v: boolean) {
  if (v && !form.modules.includes(m.code)) form.modules.push(m.code)
  if (!v) form.modules = form.modules.filter((c) => c !== m.code)
}

async function load() {
  loading.value = true
  try {
    tenants.value = (await getTenants()) ?? []
  } catch (e) {
    // 旧版后端尚未提供 /api/tenants（未部署新 jar）时降级为空列表，不阻塞页面渲染
    console.warn('[tenants] 客户列表加载失败（旧版后端可能未提供 /api/tenants）', e)
    tenants.value = []
  } finally {
    loading.value = false
  }
}

/** 停用/启用租户（R34 实测补入口）：停用后该租户用户即时拒绝新请求（后端 TenantModuleInterceptor/登录门） */
async function toggleTenant(row: TenantVO) {
  const disabling = row.status !== 0
  try {
    await ElMessageBox.confirm(
      disabling
        ? `确认停用客户「${row.name}」？停用后该客户全部用户将无法登录与访问。`
        : `确认启用客户「${row.name}」？`,
      '提示',
      { type: 'warning' }
    )
  } catch {
    return
  }
  await updateTenant(row.id, { status: disabling ? 0 : 1 })
  ElMessage.success(disabling ? '已停用' : '已启用')
  await load()
}

/** 重置客户管理员密码：输入新临时口令，目标账号下次登录强制改密、现有会话即时失效 */
async function resetAdminPwd(row: TenantVO) {
  let password: string
  try {
    const { value } = await ElMessageBox.prompt(
      `为客户「${row.name}」的管理员 ${row.adminUsername} 设置新临时密码（至少 6 位）。对方下次登录须改密，现有会话将被注销。`,
      '重置管理员密码',
      {
        inputType: 'password',
        inputPattern: /^.{6,}$/,
        inputErrorMessage: '密码至少 6 位',
        confirmButtonText: '重置',
        cancelButtonText: '取消'
      }
    )
    password = value
  } catch {
    return
  }
  await resetTenantAdminPassword(row.id, password)
  ElMessage.success(`已重置 ${row.adminUsername} 的密码`)
}

onMounted(async () => {
  catalog.value = (await getLicenseCatalog()) ?? []
  if (catalog.value.length) catalogCount.value = catalog.value.length
  await load()
})

async function submitCreate() {
  if (!form.name.trim()) {
    ElMessage.warning('请填写客户名称')
    return
  }
  if (!form.username.trim()) {
    ElMessage.warning('请填写管理员登录名')
    return
  }
  if (!form.password || form.password.length < 6) {
    ElMessage.warning('初始密码至少 6 位')
    return
  }
  const badWl = badBrandUrl(form.wlLogoUrl, form.wlLoginBgUrl, form.wlFaviconUrl)
  if (badWl) {
    ElMessage.warning(`客户白标地址格式不正确：${badWl}（需为 http(s):// 开头的地址或 / 开头的站内路径）`)
    return
  }
  creating.value = true
  try {
    const tid = await createTenant({
      name: form.name.trim(),
      contact: form.contact || undefined,
      phone: form.phone || undefined,
      username: form.username.trim(),
      nickname: form.nickname || undefined,
      password: form.password,
      modules: form.modules.length ? form.modules : undefined,
      expiry: form.expiry || undefined,
      whiteLabel: {
        systemName: form.wlSystemName.trim() || form.name.trim(),
        logoUrl: form.wlLogoUrl.trim() || '/logo.png',
        loginBgUrl: form.wlLoginBgUrl.trim() || undefined,
        faviconUrl: form.wlFaviconUrl.trim() || undefined,
      },
    })
    ElMessage.success(`客户已开通（ID ${tid}）`)
    createVisible.value = false
    await load()
  } finally {
    creating.value = false
  }
}

function openDrawer(row: TenantVO) {
  drawerTenantId.value = row.id
  drawerTenantName.value = row.name
  drawerVisible.value = true
}

function openWhiteLabel(row: TenantVO) {
  wlTarget.value = row
  wlForm.systemName = row.whiteLabelName ?? row.name
  wlForm.logoUrl = '/logo.png'
  wlForm.loginBgUrl = ''
  wlForm.faviconUrl = ''
  wlVisible.value = true
  // 回显租户已配置项：假默认值 + 保存会静默覆盖目标租户已配置的品牌（数据破坏流）
  void getTenantWhiteLabel(row.id).then((wl) => {
    if (!wl || wlTarget.value?.id !== row.id) return
    wlForm.systemName = wl.systemName || row.whiteLabelName || row.name
    wlForm.logoUrl = wl.logoUrl ?? '/logo.png'
    wlForm.loginBgUrl = wl.loginBgUrl ?? ''
    wlForm.faviconUrl = wl.faviconUrl ?? ''
  }).catch(() => {
    /* 未配置/读取失败保持默认值 */
  })
}

async function submitWhiteLabel() {
  if (!wlForm.systemName.trim()) {
    ElMessage.warning('系统名称不能为空')
    return
  }
  const bad = badBrandUrl(wlForm.logoUrl, wlForm.loginBgUrl, wlForm.faviconUrl)
  if (bad) {
    ElMessage.warning(`品牌地址格式不正确：${bad}（需为 http(s):// 开头的地址或 / 开头的站内路径）`)
    return
  }
  if (!wlTarget.value) return
  savingWl.value = true
  try {
    await updateTenantWhiteLabel(wlTarget.value.id, {
      systemName: wlForm.systemName.trim(),
      logoUrl: wlForm.logoUrl.trim() || '/logo.png',
      loginBgUrl: wlForm.loginBgUrl.trim() || undefined,
      faviconUrl: wlForm.faviconUrl.trim() || undefined,
    })
    ElMessage.success('白标已保存')
    wlVisible.value = false
    await load()
  } finally {
    savingWl.value = false
  }
}

function viewSite(row: TenantVO) {
  router.push({ path: '/dashboard', query: { tenantId: String(row.id), tenantName: row.name } })
}
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 12px;
  align-items: center;
}
.toolbar-tip {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.module-pick {
  padding: 0 8px;
}
.mod-group {
  margin-bottom: 12px;
}
.group-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 4px;
  display: flex;
  align-items: center;
  gap: 8px;
}
.platform-hint,
.premium-hint {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}
</style>
