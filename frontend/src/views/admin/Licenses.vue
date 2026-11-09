<template>
  <PageContainer>
    <template #title>模块授权</template>
    <template #description>付费模块开通 / 吊销 / 激活码签发（免费模块始终可用）</template>

    <el-card shadow="never">
      <div class="toolbar">
        <!-- 真实租户下拉：客户主表（sys_tenant）——开通向导创建的客户在此可选 -->
        <el-select v-model="tenantId" placeholder="租户" style="width: 170px" @change="load">
          <el-option v-for="t in tenants" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
        <el-radio-group v-model="filterTier" size="small" style="margin-left: 10px">
          <el-radio-button value="all">全部</el-radio-button>
          <el-radio-button value="granted">已开通</el-radio-button>
          <el-radio-button value="not-granted">未开通</el-radio-button>
          <el-radio-button value="expiring">快到期</el-radio-button>
        </el-radio-group>
        <el-button text type="primary" @click="activateVisible = true">输入激活码</el-button>
        <el-button v-if="userStore.isSuperAdmin" text type="primary" @click="genVisible = true">签发激活码</el-button>
      </div>

      <el-table :data="filteredRows" style="margin-top: 12px" v-loading="loading">
        <el-table-column prop="code" label="模块码" width="120" />
        <el-table-column prop="name" label="名称" width="110" />
        <el-table-column prop="group" label="分组" width="110" />
        <el-table-column label="层级" width="90">
          <template #default="{ row }">
            <el-tag :type="row.tier === 'FREE' ? 'info' : 'warning'" size="small">
              {{ row.tier === 'FREE' ? '免费' : '高阶' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tag v-if="row.tier === 'FREE'" type="success" size="small">永久免费</el-tag>
            <el-tag v-else-if="row.granted && !row.expired" type="success" size="small">已开通</el-tag>
            <el-tag v-else-if="row.expired" type="danger" size="small">已过期</el-tag>
            <el-tag v-else type="info" size="small">未开通</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="到期日" width="110">
          <template #default="{ row }">
            <span v-if="row.expiresAt && daysLeft(row.expiresAt) <= 30" style="color: #ef4444; font-weight: 600">
              {{ row.expiresAt.slice(0, 10) }} ({{ daysLeft(row.expiresAt) }}d)
            </span>
            <span v-else>{{ row.expiresAt ? row.expiresAt.slice(0, 10) : '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <template v-if="row.tier === 'PREMIUM'">
              <!-- 方案A（2026-11-05）：付费模块禁止直接开通（后端 grant 已拒 premium），
                   开通/续费统一走签发激活码 → 客户激活（本页也可「输入激活码」代激活） -->
              <el-button
                v-if="userStore.isSuperAdmin && (!row.granted || row.expired)"
                size="small"
                type="primary"
                plain
                @click="openGenerateFor(row)"
              >签发码</el-button>
              <el-button
                v-if="row.granted"
                size="small"
                type="danger"
                plain
                :disabled="revoking || pendingRevokes.has(row.code)"
                @click="onRevoke(row)"
              >吊销</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 激活码输入 -->
    <el-dialog v-model="activateVisible" title="输入激活码" width="520px" append-to-body>
      <el-input v-model="activateCode" type="textarea" :rows="3" placeholder="粘贴激活码（EMSL1.…）" />
      <template #footer>
        <el-button @click="activateVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onActivate">激活</el-button>
      </template>
    </el-dialog>

    <!-- 激活码签发 -->
    <el-dialog v-model="genVisible" title="签发激活码" width="560px" append-to-body>
      <el-form label-width="90px" size="small">
        <el-form-item label="付费模块">
          <el-checkbox-group v-model="genModules">
            <el-checkbox v-for="def in premiumDefs" :key="def.code" :value="def.code">{{ def.name }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="到期日">
          <!-- @keydown.enter.stop：日期框内按 Enter 确认选择，但事件冒泡会关闭整个签发弹窗
               并丢失已填的模块勾选（R71 实测）。阻断后 Enter 只确认日期。 -->
          <el-date-picker v-model="genExpiry" value-format="YYYY-MM-DD" style="width: 180px" @keydown.enter.stop />
        </el-form-item>
      </el-form>
      <div v-if="genCode" class="gen-result">
        <el-input :model-value="genCode" type="textarea" :rows="3" readonly />
        <el-button size="small" style="margin-top: 8px" @click="copyCode">复制</el-button>
      </div>
      <template #footer>
        <el-button @click="genVisible = false">关闭</el-button>
        <el-button type="primary" :loading="generating" @click="onGenerate">生成激活码</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import {
  getLicenseStatus, getLicenseCatalog, generateLicenseCode,
  activateLicense, revokeLicense,
  type LicenseStatus
} from '@/api/license'
import { useUserStore } from '@/stores/user'
import { getTenants } from '@/api/tenant'

const userStore = useUserStore()
const tenants = ref<{ id: number; name: string }[]>([])
const tenantId = ref<number | undefined>(undefined)
const rows = ref<LicenseStatus[]>([])
const loading = ref(false)
const saving = ref(false)
const revoking = ref(false)
/** 行级吊销 pending（复审 P2-3：confirm 期间锁该行，防叠框竞态） */
const pendingRevokes = ref(new Set<string>())
const activateVisible = ref(false)
const activateCode = ref('')
const genVisible = ref(false)
const genModules = ref<string[]>([])
const genExpiry = ref('')
const genCode = ref('')
const generating = ref(false)

const premiumDefs = ref<{ code: string; name: string }[]>([])
const filterTier = ref('all')

const filteredRows = computed(() => {
  if (filterTier.value === 'all') return rows.value
  if (filterTier.value === 'granted') return rows.value.filter((r) => r.granted)
  if (filterTier.value === 'not-granted') return rows.value.filter((r) => !r.granted)
  if (filterTier.value === 'expiring') return rows.value.filter((r) => r.expiresAt && daysLeft(r.expiresAt) <= 30)
  return rows.value
})

function daysLeft(expiresAt: string): number {
  if (!expiresAt) return 999
  return Math.max(0, Math.ceil((new Date(expiresAt).getTime() - Date.now()) / 86400000))
}

async function load() {
  if (tenantId.value === undefined) return
  loading.value = true
  try {
    rows.value = (await getLicenseStatus(tenantId.value)) ?? []
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  const list = (await getTenants()) ?? []
  tenants.value = list.map((t) => ({ id: t.id, name: t.name }))
  if (list.length) tenantId.value = list[0].id
  premiumDefs.value = ((await getLicenseCatalog()) ?? [])
      .filter((d) => d.tier === 'PREMIUM')
      .map((d) => ({ code: d.code, name: d.name }))
  await load()
})

/** 打开签发激活码对话框并预选目标模块（方案A：付费模块开通/续费唯一入口） */
function openGenerateFor(row: LicenseStatus) {
  genModules.value = [row.code]
  genExpiry.value = ''
  genCode.value = ''
  genVisible.value = true
}

async function onRevoke(row: LicenseStatus) {
  // 复审 P2-3：pending 前置于确认框（防多框叠加竞态），行级标记（不误伤其他行），吞取消
  if (pendingRevokes.value.has(row.code)) return
  pendingRevokes.value.add(row.code)
  try {
    await ElMessageBox.confirm(`吊销「${row.name}」？吊销后该功能立即不可用。`, '确认', { type: 'warning' })
  } catch {
    return // 用户取消
  } finally {
    // confirm 关闭（无论确认/取消）即解除行级 pending；请求期用独立 revoking 锁全表按钮防重复提交
  }
  pendingRevokes.value.delete(row.code)
  const tid = tenantId.value
  if (tid === undefined) return
  revoking.value = true
  try {
    await revokeLicense(tid, row.code)
    ElMessage.success('已吊销')
    await load()
  } finally {
    revoking.value = false
  }
}

async function onGenerate() {
  if (!genModules.value.length) {
    ElMessage.warning('请选择至少一个模块')
    return
  }
  if (!genExpiry.value) {
    ElMessage.warning('请选择到期日')
    return
  }
  const tid = tenantId.value
  if (tid === undefined) return
  generating.value = true
  try {
    // 码绑定当前页所选租户（复审 P2-6）
    const res = await generateLicenseCode(tid, genModules.value, genExpiry.value)
    genCode.value = res.code
  } finally {
    generating.value = false
  }
}

async function onActivate() {
  if (!activateCode.value.trim()) {
    ElMessage.warning('请粘贴激活码')
    return
  }
  const tid = tenantId.value
  if (tid === undefined) return
  saving.value = true
  try {
    await activateLicense(tid, activateCode.value.trim())
    ElMessage.success('激活成功')
    // 复审 P3-15：清空输入，重开对话框不留残码
    activateCode.value = ''
    activateVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

function copyCode() {
  navigator.clipboard.writeText(genCode.value)
  ElMessage.success('已复制')
}
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
}
.gen-result {
  margin-top: 8px;
}
</style>
