<template>
  <PageContainer>
    <template #title>站点管理</template>
    <template #description>租户 → 站点 → 设备的入口：点击站点名查看运行、告警与账单</template>
    <template #actions>
      <!-- 写操作按后端 @SaCheckRole(admin) 对齐：普通用户隐藏写按钮（所见即所得，免提交才 403） -->
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">新建站点</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadSites">
      <template #search>
        <el-input
          v-model="keyword"
          placeholder="搜索站点名"
          clearable
          style="width: 240px"
          @change="refresh"
        />
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column v-if="isSuperAdmin" label="所属客户" width="140">
        <template #default="{ row }">{{ tenantName(row.tenantId) }}</template>
      </el-table-column>
      <el-table-column label="站点名称" min-width="190" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button link type="primary" @click="openSite(row.id)">{{ row.name }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="设备" width="90">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDevices(row.id)">{{ deviceCount(row.id) }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] ?? row.type ?? '--' }}</template>
      </el-table-column>
      <!-- 状态前移：10 列合计约 1450px，1280 视口默认只看得到前 5~6 列，
           关键状态不能落到横向滚动之后才可见（走查实测） -->
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="address" label="地址" min-width="180" show-overflow-tooltip />
      <el-table-column label="装机容量(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.capacityKw) }}</template>
      </el-table-column>
      <el-table-column label="变压器容量(kVA)" width="140">
        <template #default="{ row }">{{ fmtNum(row.transformerKva) }}</template>
      </el-table-column>
      <el-table-column label="收益测算台账" width="130">
        <template #default="{ row }">
          <el-tooltip v-if="missingLedger(row).length" placement="top" :content="`未配置：${missingLedger(row).join('、')}`">
            <el-tag type="warning" size="small">未配齐</el-tag>
          </el-tooltip>
          <el-tag v-else type="success" size="small">已配置</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="充电定价" width="170">
        <template #default="{ row }">
          <!-- 定价随 effective_date 生效；改价不影响历史账单（按当日生效值回溯取数） -->
          <span v-if="pricingMap[row.id]">
            {{ pricingMap[row.id]!.energyPrice }}/{{ pricingMap[row.id]!.servicePrice }} 元
            <div class="pricing-date">生效 {{ pricingMap[row.id]!.effectiveDate }}</div>
          </span>
          <el-tag v-else-if="pricingStatus[row.id] === 'load_failed'" type="danger" size="small" @click="refreshPricing(row.id)">
            定价查询失败（点击重试）
          </el-tag>
          <el-tag v-else type="warning" size="small">未配置(按 0 计)</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="250" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openSite(row.id)">详情</el-button>
          <el-button size="small" link type="primary" @click="openReadiness(row)">就绪度</el-button>
          <el-button v-if="isAdmin" size="small" link type="primary" @click="openPricing(row)">充电定价</el-button>
          <el-button v-if="isAdmin" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <SiteReadinessDrawer ref="readinessDrawer" v-model="readinessVisible" />

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑站点' : '新建站点'"
      :size="560"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top" :rules="formRules" ref="siteFormRef">
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="站点类型" prop="type" required>
          <!-- 后端 SiteSaveReq @NotBlank：factory / evcs / home -->
          <el-select v-model="form.type" placeholder="选择站点类型" style="width: 100%">
            <el-option label="工商业园区" value="factory" />
            <el-option label="光储充站" value="evcs" />
            <el-option label="家庭储能" value="home" />
          </el-select>
        </el-form-item>
        <el-form-item label="地址">
          <el-input v-model="form.address" />
        </el-form-item>
        <el-form-item label="装机容量(kW)">
          <el-input-number v-model="form.capacityKw" :min="0" style="width: 100%" />
        </el-form-item>
        <el-form-item label="变压器容量(kVA)">
          <el-input-number v-model="form.transformerKva" :min="0" style="width: 100%" />
        </el-form-item>
        <el-divider content-position="left">收益测算台账（可选）</el-divider>
        <el-form-item label="初始投资额(元)">
          <el-input-number v-model="form.initialInvestment" :min="0" :controls="false" style="width: 100%" />
          <div class="ledger-tip">收益分析页的投资回收期测算；留空则该站点显示“未配置”</div>
        </el-form-item>
        <el-form-item label="光伏装机容量(kW)">
          <el-input-number v-model="form.pvCapacityKw" :min="0" :controls="false" style="width: 100%" />
          <div class="ledger-tip">AI 光伏出力预测的容量基数；留空则预测接口拒绝计算</div>
        </el-form-item>
        <el-form-item label="储能额定功率(kW)">
          <el-input-number v-model="form.storagePowerKw" :min="0" :controls="false" style="width: 100%" />
          <div class="ledger-tip">AI 调度建议的充放电功率上限；留空则建议接口拒绝计算</div>
        </el-form-item>
      </el-form>
    </FormDrawer>

    <FormDrawer
      v-model="pricingVisible"
      :title="`充电定价 - ${pricingSiteName}`"
      :size="440"
      :loading="pricingSaving"
      @submit="onSavePricing"
    >
      <el-alert
        v-if="!pricingConfigured"
        type="info"
        :closable="false"
        show-icon
        title="该站点尚未配置充电定价，充电收益暂按 0 计"
        style="margin-bottom: 16px"
      />
      <el-form v-loading="pricingLoading" :model="pricingForm" label-position="top">
        <el-form-item label="电费(元/kWh)">
          <el-input-number v-model="pricingForm.energyPrice" :min="0" :max="100" :precision="4" :step="0.1" style="width: 100%" @input="(v: number | undefined) => (rawEnergyInput = v ?? null)" />
        </el-form-item>
        <el-form-item label="服务费(元/kWh)">
          <el-input-number v-model="pricingForm.servicePrice" :min="0" :max="100" :precision="4" :step="0.1" style="width: 100%" @input="(v: number | undefined) => (rawServiceInput = v ?? null)" />
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import SiteReadinessDrawer from '@/components/site/SiteReadinessDrawer.vue'
import { useUserStore } from '@/stores/user'
import { fmtNum } from '@/utils/format'
import { listSites, createSite, updateSite, deleteSite, type Site } from '@/api/site'
import { getTenants, type TenantVO } from '@/api/tenant'
import { getEvcsPricing, setEvcsPricing, type EvcsPricing } from '@/api/evcs'

import { listDevices, type Device } from '@/api/device'

const keyword = ref('')
const userStore = useUserStore()
const isSuperAdmin = computed(() => userStore.isSuperAdmin)
const isAdmin = computed(() => userStore.isAdmin)
const router = useRouter()
const tenants = ref<TenantVO[]>([])
const tenantNames = new Map<number, string>()
function tenantName(id?: number) {
  return id == null ? '--' : tenantNames.get(id) ?? `#${id}`
}
const devicesBySite = ref<Record<number, number>>({})
function deviceCount(id: number) { return devicesBySite.value[id] ?? 0 }
function openSite(id: number) { void router.push(`/sites/${id}`) }
function openDevices(id: number) { void router.push({ path: '/asset/devices', query: { siteId: String(id) } }) }

/** Site 已含 capacityKw/台账字段，别名保持原引用名不动 */
type SiteWithCapacity = Site

const TYPE_LABELS: Record<string, string> = {
  factory: '工商业园区',
  evcs: '光储充站',
  home: '家庭储能'
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const readinessDrawer = ref<InstanceType<typeof SiteReadinessDrawer>>()
const readinessVisible = ref(false)

/** 打开就绪度抽屉：先记站点再显示，抽屉打开时再拉清单 */
function openReadiness(row: Site) {
  readinessDrawer.value?.open(row)
  readinessVisible.value = true
}
const dialogVisible = ref(false)
const siteFormRef = ref()
const formRules = {
  name: [{ required: true, message: '站点名称必填', trigger: 'blur' }],
  type: [{ required: true, message: '站点类型必选', trigger: 'change' }]
}
// 后端 SiteSaveReq name/type @NotBlank（复审 F-10：前端过松→400 白板校验补齐）
const form = reactive<Partial<SiteWithCapacity>>({ name: '', address: '', capacityKw: 0, transformerKva: 0, status: 1 })

/** 列表最新一页的站点台账快照（编辑时「清空后保持原值」的还原来源） */
const ledgerCache = new Map<number, SiteWithCapacity>()

async function loadSites(params: { page: number; size: number }) {
  const res = (await listSites({
    pageNum: params.page,
    pageSize: params.size,
    name: keyword.value || undefined
  })) as { records?: Site[]; list?: Site[]; total?: number }
  const rows = res.records ?? res.list ?? []
  ledgerCache.clear()
  for (const r of rows) ledgerCache.set(r.id, r as SiteWithCapacity)
  // 逐站拉当前生效定价（未配置返回 null，按 0 计费），列表内联展示单价与生效日
  const map: Record<number, EvcsPricing> = {}
  const status: Record<number, 'unconfigured' | 'loaded' | 'load_failed'> = {}
  await Promise.all(
    rows.map(async (s) => {
      try {
        const p = await getEvcsPricing(s.id)
        if (p) {
          map[s.id] = p
          status[s.id] = 'loaded'
        } else {
          status[s.id] = 'unconfigured'
        }
      } catch {
        status[s.id] = 'load_failed'
      }
    })
  )
  pricingMap.value = map
  pricingStatus.value = status
  return { records: rows, total: res.total }
}

/** 站点ID → 当前生效充电定价（定价列内联展示） */
const pricingMap = ref<Record<number, EvcsPricing | undefined>>({})
/** 站点定价查询状态：unconfigured / loaded / load_failed */
const pricingStatus = ref<Record<number, 'unconfigured' | 'loaded' | 'load_failed'>>({})

onMounted(() => {
  /* ProTable 首屏自行触发 loadSites；此处无需额外动作 */
})
async function loadAux() {
  if (isSuperAdmin.value) {
    try {
      tenants.value = await getTenants()
      for (const t of tenants.value) tenantNames.set(t.id, t.name)
    } catch { tenants.value = [] }
  }
  try {
    const rows = await listDevices()
    const counts: Record<number, number> = {}
    for (const d of (Array.isArray(rows) ? rows : rows.records ?? []) as Device[]) {
      if (d.siteId != null) counts[d.siteId] = (counts[d.siteId] ?? 0) + 1
    }
    devicesBySite.value = counts
  } catch { devicesBySite.value = {} }
}
void loadAux()

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: SiteWithCapacity) {
  if (row) {
    Object.assign(form, row)
  } else {
    // status 为后端 Integer（1=启用），type 为必填枚举（factory/evcs/home）
    // 台账三字段必须显式重置：Object.assign 是合并，不重置会把上一次编辑站点的投资额/容量带进新站点
    Object.assign(form, {
      id: undefined, name: '', type: 'factory', address: '', capacityKw: 0, transformerKva: 0, status: 1,
      initialInvestment: undefined, pvCapacityKw: undefined, storagePowerKw: undefined
    })
  }
  dialogVisible.value = true
}

/** 收益测算所依赖的台账字段中尚未配置的项，用于列表标记与悬浮提示 */
function missingLedger(row: SiteWithCapacity): string[] {
  const missing: string[] = []
  if (row.initialInvestment == null) missing.push('初始投资额')
  if (row.pvCapacityKw == null) missing.push('光伏装机容量')
  if (row.storagePowerKw == null) missing.push('储能额定功率')
  return missing
}

const saving = ref(false)
async function onSave() {
  // 复审 F-10：提交前本地校验（原来星号仅装饰，空名称直提→后端 400）
  try {
    await siteFormRef.value?.validate()
  } catch {
    return
  }
  // 编辑时台账三字段被清空：后端 updateById 跳过 null（未传即保持原值），
  // 界面却显示"保存成功"+留空语义——把原值回填进表单并如实提示，不再假装清空成功
  if (form.id) {
    const ledgerKeys = ['initialInvestment', 'pvCapacityKw', 'storagePowerKw'] as const
    const cleared = ledgerKeys.filter((k) => form[k] == null)
    if (cleared.length > 0) {
      const original = form.id != null ? ledgerCache.get(form.id) : undefined
      if (original) {
        for (const k of cleared) {
          ;(form as Record<string, unknown>)[k] = original[k]
        }
        ElMessage.info('台账字段不支持清空（后端留空即保持原值），已还原为原值')
      }
    }
  }
  saving.value = true
  try {
    if (form.id) await updateSite(form.id, form)
    else await createSite(form)
    ElMessage.success('保存成功')
    dialogVisible.value = false
    tableRef.value?.reload()
  } finally {
    saving.value = false
  }
}

/** 单站定价查询重试（列表行点击触发） */
async function refreshPricing(siteId: number) {
  try {
    const p = await getEvcsPricing(siteId)
    if (p) {
      pricingMap.value = { ...pricingMap.value, [siteId]: p }
      pricingStatus.value = { ...pricingStatus.value, [siteId]: 'loaded' }
    } else {
      pricingMap.value = { ...pricingMap.value, [siteId]: undefined }
      pricingStatus.value = { ...pricingStatus.value, [siteId]: 'unconfigured' }
    }
  } catch {
    pricingStatus.value = { ...pricingStatus.value, [siteId]: 'load_failed' }
  }
}

const pricingVisible = ref(false)
const pricingLoading = ref(false)
const pricingSaving = ref(false)
const pricingSiteId = ref<number>()
const pricingSiteName = ref('')
/** 后端已有启用定价行；false 时弹窗顶部提示“暂按 0 计” */
const pricingConfigured = ref(false)
const pricingForm = reactive<{ energyPrice?: number; servicePrice?: number }>({})

async function openPricing(row: Site) {
  pricingSiteId.value = row.id
  pricingSiteName.value = row.name
  // 先清空：避免上一个站点的价格在加载期间闪现，被误当作本站点现价保存
  pricingForm.energyPrice = undefined
  pricingForm.servicePrice = undefined
  pricingConfigured.value = false
  pricingVisible.value = true
  pricingLoading.value = true
  try {
    const cur = await getEvcsPricing(row.id)
    if (cur) {
      pricingConfigured.value = true
      pricingForm.energyPrice = cur.energyPrice
      pricingForm.servicePrice = cur.servicePrice
    }
  } catch {
    // 留空 + 不置 pricingConfigured，保存时会提示填写
  } finally {
    pricingLoading.value = false
  }
}

let rawEnergyInput: string | number | null = null
let rawServiceInput: string | number | null = null

async function onSavePricing() {
  if (pricingSiteId.value == null || pricingForm.energyPrice == null || pricingForm.servicePrice == null) {
    ElMessage.warning('请填写电费与服务费单价')
    return
  }
  // el-input-number 会把越界输入静默钳位到 min/max（R75 实测：填 -1 实际是 0），
  // 用户以为存了原值——保存前显式提示，让用户知情
  const clamped: string[] = []
  if (rawEnergyInput !== null && Number(rawEnergyInput) !== pricingForm.energyPrice) clamped.push(`电费 ${rawEnergyInput} → ${pricingForm.energyPrice}`)
  if (rawServiceInput !== null && Number(rawServiceInput) !== pricingForm.servicePrice) clamped.push(`服务费 ${rawServiceInput} → ${pricingForm.servicePrice}`)
  if (clamped.length) {
    ElMessage.warning(`输入超出范围（0~100），已按边界值保存：${clamped.join('、')}`)
  }
  rawEnergyInput = null
  rawServiceInput = null
  pricingSaving.value = true
  try {
    await setEvcsPricing({
      siteId: pricingSiteId.value,
      energyPrice: pricingForm.energyPrice,
      servicePrice: pricingForm.servicePrice
    })
    ElMessage.success('充电定价已保存')
    pricingVisible.value = false
    // 刷新列表内联的定价列（生效日期随新行变化）
    tableRef.value?.reload()
  } finally {
    pricingSaving.value = false
  }
}

async function onDelete(row: Site) {
  // 走查02 P2-3：后端删除站点不检查关联数据（仅软删站点行），设备/定价/账单按 siteId 残留——
  // 确认框必须明示残留后果，避免误删在用站点（实证 R98）
  await ElMessageBox.confirm(
    `确认删除站点「${row.name}」？站点下的设备、接入密钥、充电定价与历史账单不会被级联清理，删除后将按站点 ID 残留；请确认站点已停用且设备已迁移。`,
    '删除站点',
    { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
  )
  await deleteSite(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>

<style scoped>
.ledger-tip {
  margin-top: 4px;
  width: 100%;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}
.pricing-date {
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
