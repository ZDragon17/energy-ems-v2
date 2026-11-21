<template>
  <PageContainer>
    <template #title>电价方案</template>
    <template #description>分时(TOU)/阶梯/需量费率方案管理，直接决定计费口径</template>
    <template #actions>
      <el-button v-if="isAdmin" type="primary" @click="openSchemeDialog()">新建方案</el-button>
    </template>

    <!-- 平台电价模板：一键引用为站点方案（平台侧维护，客户只读+引用） -->
    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div style="display: flex; align-items: center; gap: 10px">
          <span style="font-weight: 600">平台电价模板</span>
          <span style="color: var(--text-muted); font-size: 12px">平台维护的标准分时电价，一键引用后可在站点方案中调整</span>
          <el-button v-if="isSuperAdmin" size="small" type="primary" plain style="margin-left: auto" @click="openTemplateDialog()">新建模板</el-button>
        </div>
      </template>
      <el-empty v-if="!templates.length" description="暂无平台模板，可直接自建方案" :image-size="56" />
      <div v-else class="tpl-grid">
        <div v-for="t in templates" :key="t.id" class="tpl-card">
          <div class="tpl-name">{{ t.name }}</div>
          <div class="tpl-meta">
            <el-tag size="small" :type="t.mode === 'tou' ? 'primary' : t.mode === 'stepped' ? 'warning' : 'info'">
              {{ t.mode === 'tou' ? '分时' : t.mode === 'stepped' ? '阶梯' : '需量' }}
            </el-tag>
            <span>{{ t.effectiveDate || '长期有效' }}</span>
          </div>
          <div class="tpl-actions">
            <template v-if="!isSuperAdmin">
              <el-button size="small" type="primary" plain @click="openCopyDialog(t)">引用此模板</el-button>
              <el-button size="small" link type="primary" @click="openDetails(t, true)">明细</el-button>
            </template>
            <template v-else>
              <el-button size="small" link type="primary" @click="openDetails(t)">明细</el-button>
              <el-button size="small" link type="primary" @click="openTemplateDialog(t)">编辑</el-button>
              <el-button size="small" link type="danger" @click="onDeleteTemplate(t)">删除</el-button>
            </template>
          </div>
        </div>
      </div>
    </el-card>

    <!-- 空列表不是「没数据」，而是「未配置」：直接给出下一步动作，避免用户以为页面坏了 -->
    <ProTable
      ref="tableRef"
      :loader="loadSchemes"
      empty-text="该站点尚未配置电价方案，点击右上角「新建方案」创建，或引用上方平台模板"
    >
      <template #search>
        <el-select v-model="siteId" style="width: 240px" @change="onSiteChange">
          <el-option label="全局默认（site=0）" :value="0" />
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="方案名称" min-width="170" />
      <el-table-column label="计费模式" width="110">
        <template #default="{ row }">
          <el-tag :type="MODE_TYPE[row.mode] ?? 'info'" disable-transitions>
            {{ MODE_LABELS[row.mode] ?? row.mode }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="生效日期" width="120">
        <template #default="{ row }">{{ row.effectiveDate || '--' }}</template>
      </el-table-column>
      <el-table-column label="当前生效" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.id === currentSchemeId" type="success" disable-transitions>生效中</el-tag>
          <span v-else>--</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openDetails(row)">费率明细</el-button>
          <el-button size="small" link type="primary" @click="openSchemeDialog(row)">编辑</el-button>
          <el-button v-if="isAdmin" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 方案新建/编辑（记录表单 → 右侧抽屉；费率明细工作台保留对话框） -->
    <FormDrawer
      v-model="schemeVisible"
      :title="form.id ? '编辑方案' : '新建方案'"
      :size="480"
      :loading="savingScheme"
      @submit="onSaveScheme"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="所属站点" required>
          <el-select v-model="form.siteId" :disabled="!!form.id" style="width: 100%">
            <el-option label="全局默认（site=0）" :value="0" />
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="方案名称" required>
          <el-input v-model="form.name" placeholder="如 2026 冬季峰谷电价" />
        </el-form-item>
        <el-form-item label="计费模式" required>
          <el-select v-model="form.mode" style="width: 100%">
            <el-option label="分时（TOU 时段电价）" value="tou" />
            <el-option label="阶梯（按电量档位）" value="stepped" />
            <el-option label="需量（按最大需量）" value="demand" :disabled="form.isTemplate !== 1" />
          </el-select>
          <div v-if="form.mode && form.mode !== 'tou'" class="form-hint">
            保存后点「费率明细」维护{{ form.mode === 'stepped' ? '阶梯档位' : '需量单价' }}
          </div>
          <div v-if="form.isTemplate !== 1" class="form-hint">
            需量（两部制）计费口径未确认，暂不支持选择
          </div>
        </el-form-item>
        <el-form-item label="生效日期">
          <!-- 复审 G-3：留空 = 长期有效（恒生效），与列表展示和后端选取语义一致 -->
          <el-date-picker v-model="form.effectiveDate" type="date" value-format="YYYY-MM-DD"
            placeholder="留空 = 长期有效" style="width: 100%" />
          <div class="form-hint">留空表示方案长期有效（立即生效）；填写日期则自该日起生效</div>
        </el-form-item>
      </el-form>
    </FormDrawer>

    <!-- 费率明细：按方案模式展示对应明细表（时段/阶梯档/需量价） -->
    <el-dialog v-model="detailVisible" :title="`费率明细 - ${currentScheme?.name ?? ''}`" width="720px">
      <!-- TOU：时段增删 -->
      <template v-if="currentScheme?.mode === 'tou'">
        <el-table :data="periods" size="small" border max-height="280">
          <el-table-column label="时段类型" width="100">
            <template #default="{ row }">
              <el-tag :type="PERIOD_TYPE[row.periodType]?.tag ?? 'info'" disable-transitions>
                {{ PERIOD_TYPE[row.periodType]?.label ?? row.periodType }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="开始" width="110">
            <template #default="{ row }">{{ fmtClock(row.startTime) }}</template>
          </el-table-column>
          <el-table-column label="结束" width="110">
            <template #default="{ row }">{{ fmtClock(row.endTime) }}</template>
          </el-table-column>
          <el-table-column label="单价(元/kWh)" width="120">
            <template #default="{ row }">{{ row.price }}</template>
          </el-table-column>
          <el-table-column v-if="!detailReadonly" label="操作" width="80">
            <template #default="{ row }">
              <el-button link type="danger" @click="onDeletePeriod(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <template v-if="!detailReadonly">
          <el-divider content-position="left">新增时段</el-divider>
          <el-form :inline="true" class="period-form">
            <el-form-item label="类型">
              <el-select v-model="periodForm.periodType" style="width: 90px">
                <el-option label="峰" value="peak" />
                <el-option label="平" value="flat" />
                <el-option label="谷" value="valley" />
              </el-select>
            </el-form-item>
            <el-form-item label="起止">
              <el-time-picker v-model="periodForm.startTime" value-format="HH:mm:ss" placeholder="开始" style="width: 110px" />
              <span style="margin: 0 4px">-</span>
              <el-time-picker v-model="periodForm.endTime" value-format="HH:mm:ss" placeholder="结束" style="width: 110px" />
            </el-form-item>
            <el-form-item label="单价">
              <el-input-number v-model="periodForm.price" :min="0" :precision="4" :step="0.1" controls-position="right" style="width: 130px" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="addingPeriod" @click="onAddPeriod">添加</el-button>
            </el-form-item>
          </el-form>
        </template>
      </template>

      <!-- 阶梯：档位增删改 -->
      <template v-else-if="currentScheme?.mode === 'stepped'">
        <el-table :data="steps" size="small" border max-height="240">
          <el-table-column prop="stepIndex" label="档位" width="70" />
          <el-table-column label="下限(kWh)" width="110">
            <template #default="{ row }">{{ row.lowerKwh }}</template>
          </el-table-column>
          <el-table-column label="上限(kWh)" width="130">
            <template #default="{ row }">{{ row.upperKwh ?? '上不封顶' }}</template>
          </el-table-column>
          <el-table-column label="单价(元/kWh)" width="120">
            <template #default="{ row }">{{ row.price }}</template>
          </el-table-column>
          <el-table-column v-if="!detailReadonly" label="操作" width="120">
            <template #default="{ row }">
              <el-button link type="primary" @click="editStep(row)">编辑</el-button>
              <el-button link type="danger" @click="onDeleteStep(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <template v-if="!detailReadonly">
          <el-divider content-position="left">{{ stepForm.id ? `编辑档位 #${stepForm.id}` : '新增档位' }}</el-divider>
          <el-form :inline="true" class="period-form">
            <el-form-item label="档位">
              <el-input-number v-model="stepForm.stepIndex" :min="1" controls-position="right" style="width: 90px" />
            </el-form-item>
            <el-form-item label="下限(kWh)">
              <el-input-number v-model="stepForm.lowerKwh" :min="0" controls-position="right" style="width: 120px" />
            </el-form-item>
            <el-form-item label="上限(kWh)">
              <el-input-number v-model="stepForm.upperKwh" :min="0" controls-position="right" style="width: 120px" placeholder="空=上不封顶" />
            </el-form-item>
            <el-form-item label="单价">
              <el-input-number v-model="stepForm.price" :min="0" :precision="4" :step="0.1" controls-position="right" style="width: 130px" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="savingDetail" @click="onSaveStep">{{ stepForm.id ? '保存修改' : '添加' }}</el-button>
              <el-button v-if="stepForm.id" @click="resetStepForm">取消</el-button>
            </el-form-item>
          </el-form>
        </template>
      </template>

      <!-- 需量：单价增删改 -->
      <template v-else-if="currentScheme?.mode === 'demand'">
        <el-table :data="demands" size="small" border max-height="240">
          <el-table-column label="需量类型" width="140">
            <template #default="{ row }">
              <el-tag :type="row.demandType === 'max' ? 'danger' : 'primary'" disable-transitions>
                {{ DEMAND_TYPE[row.demandType] ?? row.demandType }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="需量电价(元/kW·月)" min-width="150">
            <template #default="{ row }">{{ row.pricePerKw }}</template>
          </el-table-column>
          <el-table-column v-if="!detailReadonly" label="操作" width="120">
            <template #default="{ row }">
              <el-button link type="primary" @click="editDemand(row)">编辑</el-button>
              <el-button link type="danger" @click="onDeleteDemand(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <template v-if="!detailReadonly">
          <el-divider content-position="left">{{ demandForm.id ? `编辑需量价 #${demandForm.id}` : '新增需量价' }}</el-divider>
          <el-form :inline="true" class="period-form">
            <el-form-item label="需量类型">
              <el-select v-model="demandForm.demandType" style="width: 130px">
                <el-option v-for="(label, t) in DEMAND_TYPE" :key="t" :label="label" :value="t" />
              </el-select>
            </el-form-item>
            <el-form-item label="需量电价">
              <el-input-number v-model="demandForm.pricePerKw" :min="0" :precision="2" :step="1" controls-position="right" style="width: 140px" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="savingDetail" @click="onSaveDemand">{{ demandForm.id ? '保存修改' : '添加' }}</el-button>
              <el-button v-if="demandForm.id" @click="resetDemandForm">取消</el-button>
            </el-form-item>
          </el-form>
        </template>
      </template>
    </el-dialog>
    <!-- 引用模板 → 站点方案 -->
    <el-dialog v-model="copyVisible" title="引用电价模板" width="420px" append-to-body>
      <el-form label-width="90px">
        <el-form-item label="模板">
          <span>{{ copyTarget?.name }}</span>
        </el-form-item>
        <el-form-item label="目标站点" required>
          <el-select v-model="copySiteId" style="width: 100%" placeholder="选择站点">
            <el-option v-for="sItem in sites" :key="sItem.id" :label="sItem.name" :value="sItem.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="copyVisible = false">取消</el-button>
        <el-button type="primary" :loading="copying" :disabled="!copySiteId" @click="onCopy">引用</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtClock } from '@/utils/format'
import { useUserStore } from '@/stores/user'
import {
  listSchemesBySite,
  getCurrentScheme,
  createScheme,
  updateScheme,
  deleteScheme,
  listPeriods,
  addPeriod,
  deletePeriod,
  listSteps,
  addStep,
  updateStep,
  deleteStep,
  listDemands,
  addDemand,
  updateDemand,
  deleteDemand,
  type TariffScheme,
  type TariffTouPeriod,
  type TariffStep,
  type TariffDemand,
  listTariffTemplates,
  copyTariffTemplate,
  createTariffTemplate,
  updateTariffTemplate,
  deleteTariffTemplate
} from '@/api/tariffScheme'
import { listSites, type Site } from '@/api/site'

const userStore = useUserStore()
const isSuperAdmin = computed(() => userStore.isSuperAdmin)
const isAdmin = computed(() => userStore.isAdmin)

const MODE_LABELS: Record<string, string> = { tou: '分时', stepped: '阶梯', demand: '需量' }
const MODE_TYPE: Record<string, 'danger' | 'primary' | 'warning'> = {
  tou: 'primary',
  stepped: 'warning',
  demand: 'danger'
}
const PERIOD_TYPE: Record<string, { label: string; tag: 'danger' | 'primary' | 'success' }> = {
  peak: { label: '峰', tag: 'danger' },
  flat: { label: '平', tag: 'primary' },
  valley: { label: '谷', tag: 'success' }
}
/** 后端 demandType 白名单：max / forecast */
const DEMAND_TYPE: Record<string, string> = { max: '按最大需量', forecast: '按预报需量' }

const tableRef = ref<InstanceType<typeof ProTable>>()
const sites = ref<Site[]>([])
const siteId = ref(0)

// ---- 平台电价模板（引用） ----
const templates = ref<TariffScheme[]>([])
const copyVisible = ref(false)
const copyTarget = ref<TariffScheme | null>(null)
const copySiteId = ref<number>()
const copying = ref(false)

async function loadTemplates() {
  try {
    templates.value = (await listTariffTemplates()) || []
  } catch {
    templates.value = []
  }
}

function openCopyDialog(t: TariffScheme) {
  copyTarget.value = t
  copySiteId.value = siteId.value || undefined
  copyVisible.value = true
}

async function onCopy() {
  if (!copySiteId.value || !copyTarget.value) return
  copying.value = true
  try {
    await copyTariffTemplate(copyTarget.value.id, copySiteId.value)
    ElMessage.success('已引用为站点方案，可再编辑调整')
    copyVisible.value = false
    siteId.value = copySiteId.value
    tableRef.value?.reload()
  } finally {
    copying.value = false
  }
}
const currentSchemeId = ref<number>()
const schemeVisible = ref(false)
const form = reactive<Partial<TariffScheme>>({})

const detailVisible = ref(false)
/** true=客户只读预览模板明细（隐藏增删控件）；false=可维护（超管模板/站点方案） */
const detailReadonly = ref(false)
const currentScheme = ref<TariffScheme | null>(null)
const periods = ref<TariffTouPeriod[]>([])
const steps = ref<TariffStep[]>([])
const demands = ref<TariffDemand[]>([])
const addingPeriod = ref(false)
const savingDetail = ref(false)
const periodForm = reactive({ periodType: 'peak', startTime: '', endTime: '', price: undefined as number | undefined })
// 阶梯档/需量价表单：id 非空为编辑态
const stepForm = reactive({
  id: undefined as number | undefined,
  stepIndex: 1,
  lowerKwh: undefined as number | undefined,
  upperKwh: undefined as number | undefined,
  price: undefined as number | undefined
})
const demandForm = reactive({
  id: undefined as number | undefined,
  demandType: 'max',
  pricePerKw: undefined as number | undefined
})

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
      // 默认展示第一个站点方案而非全局默认（site=0）：
      // 多站点租户首次进入即可看到自己的站点方案，避免误判"没配站点方案"（第三轮走查 B3）
      if (siteId.value === 0 && sites.value.length > 0) {
        siteId.value = sites.value[0].id
        void loadCurrent()
        refresh()
      }
    })
    .catch(() => { /* 站点列表失败时仍可用全局默认 */ })
  void loadTemplates()
  void loadCurrent() // 内部对 site=0 半配置态自兜底
})

async function loadCurrent() {
  // 全局默认（site=0）没有站点级生效方案的概念：后端 currentScheme(0) 会 404，
  // 初始加载与用户手动切换都跳过，保持空态（0→1 走查 R64）
  if (siteId.value === 0) {
    currentSchemeId.value = undefined
    return
  }
  currentSchemeId.value = await getCurrentScheme(siteId.value)
    .then((r) => r?.id)
    .catch(() => undefined)
}

function onSiteChange() {
  void loadCurrent()
  refresh()
}

/** 后端按站点返回裸数组：客户端切片；全局默认(site=0) 无站点方案概念，直接空态 */
async function loadSchemes(params: { page: number; size: number }) {
  if (siteId.value === 0) {
    return { records: [], total: 0 }
  }
  const all = (await listSchemesBySite(siteId.value)) || []
  const from = (params.page - 1) * params.size
  return { records: all.slice(from, from + params.size), total: all.length }
}

function refresh() {
  tableRef.value?.refresh()
}

function openSchemeDialog(row?: TariffScheme) {
  if (row) {
    Object.assign(form, row, { isTemplate: 0 })
  } else {
    Object.assign(form, {
      id: undefined,
      siteId: siteId.value,
      name: '',
      mode: 'tou',
      effectiveDate: undefined,
      isTemplate: 0
    })
  }
  schemeVisible.value = true
}

const savingScheme = ref(false)
async function onSaveScheme() {
  if (!form.name || !form.mode || (form.siteId == null && !form.isTemplate)) {
    ElMessage.warning(form.isTemplate ? '请填写方案名称与计费模式' : '请填写方案名称、所属站点与计费模式')
    return
  }
  savingScheme.value = true
  try {
    if (form.isTemplate) {
      if (form.id) await updateTariffTemplate(form.id, form)
      else await createTariffTemplate(form)
    } else {
      if (form.id) await updateScheme(form.id, form)
      else await createScheme(form)
    }
  } finally {
    savingScheme.value = false
  }
  ElMessage.success('保存成功')
  schemeVisible.value = false
  if (form.isTemplate) {
    void loadTemplates()
  } else {
    void loadCurrent()
    tableRef.value?.reload()
  }
}

/** 平台模板新建/编辑（复用方案抽屉：模板不绑站点） */
function openTemplateDialog(t?: TariffScheme) {
  if (t) {
    Object.assign(form, t, { isTemplate: 1 })
  } else {
    Object.assign(form, { id: undefined, siteId: undefined, name: '', mode: 'tou', effectiveDate: undefined, isTemplate: 1 })
  }
  schemeVisible.value = true
}

async function onDeleteTemplate(t: TariffScheme) {
  await ElMessageBox.confirm(`确认删除平台模板「${t.name}」？客户已引用的站点方案不受影响。`, '提示', {
    type: 'warning'
  })
  await deleteTariffTemplate(t.id)
  ElMessage.success('模板已删除')
  void loadTemplates()
}

async function onDelete(row: TariffScheme) {
  await ElMessageBox.confirm(`确认删除方案「${row.name}」？删除后该站点将回退到全局默认费率。`, '提示', {
    type: 'warning'
  })
  await deleteScheme(row.id)
  ElMessage.success('已删除')
  void loadCurrent()
  tableRef.value?.reload()
}

/** 打开费率明细：按方案模式拉对应明细表；readonly=true 为客户只读预览模板 */
async function openDetails(row: TariffScheme, readonly = false) {
  currentScheme.value = row
  detailVisible.value = true
  detailReadonly.value = readonly
  periods.value = []
  steps.value = []
  demands.value = []
  resetStepForm()
  resetDemandForm()
  if (row.mode === 'tou') periods.value = (await listPeriods(row.id)) || []
  else if (row.mode === 'stepped') steps.value = (await listSteps(row.id)) || []
  else if (row.mode === 'demand') demands.value = (await listDemands(row.id)) || []
}

/** 时段不重叠校验（后端未做，前端兜底）：[start,end) 与任一既有时段相交即拒绝 */
function overlapExists(start: string, end: string): boolean {
  return periods.value.some((p) => start < p.endTime && end > p.startTime)
}

async function onAddPeriod() {
  const { periodType, startTime, endTime, price } = periodForm
  if (!startTime || !endTime || price == null) {
    ElMessage.warning('请补全起止时间与单价')
    return
  }
  if (startTime >= endTime) {
    ElMessage.warning('开始时间须早于结束时间（不支持跨零点，结束上限 23:59:59）')
    return
  }
  if (periods.value.length && overlapExists(startTime, endTime)) {
    ElMessage.warning('新增时段与既有时段重叠，请调整')
    return
  }
  if (!currentScheme.value) return
  addingPeriod.value = true
  try {
    await addPeriod(currentScheme.value.id, { periodType, startTime, endTime, price })
    periods.value = (await listPeriods(currentScheme.value.id)) || []
    ElMessage.success('时段已添加')
  } finally {
    addingPeriod.value = false
  }
}

async function onDeletePeriod(row: TariffTouPeriod) {
  if (!currentScheme.value) return
  await deletePeriod(currentScheme.value.id, row.id)
  periods.value = (await listPeriods(currentScheme.value.id)) || []
  ElMessage.success('时段已删除')
}

// ==================== 阶梯档（stepped） ====================

function resetStepForm() {
  Object.assign(stepForm, {
    id: undefined,
    // 新档位默认接在最大档位之后
    stepIndex: steps.value.reduce((max, s) => Math.max(max, s.stepIndex), 0) + 1,
    lowerKwh: undefined,
    upperKwh: undefined,
    price: undefined
  })
}

function editStep(row: TariffStep) {
  Object.assign(stepForm, {
    id: row.id,
    stepIndex: row.stepIndex,
    lowerKwh: row.lowerKwh,
    upperKwh: row.upperKwh ?? undefined,
    price: row.price
  })
}

async function onSaveStep() {
  if (!currentScheme.value) return
  const { stepIndex, lowerKwh, upperKwh, price } = stepForm
  if (stepIndex == null || lowerKwh == null || price == null) {
    ElMessage.warning('请补全档位、下限与单价')
    return
  }
  if (price < 0) {
    ElMessage.warning('单价不能为负')
    return
  }
  // 上限可空（上不封顶）；给定时须大于下限（与后端校验一致）
  if (upperKwh != null && upperKwh <= lowerKwh) {
    ElMessage.warning('上限须大于下限（留空表示上不封顶）')
    return
  }
  savingDetail.value = true
  try {
    const payload = { stepIndex, lowerKwh, upperKwh: upperKwh ?? undefined, price }
    if (stepForm.id) await updateStep(currentScheme.value.id, stepForm.id, payload)
    else await addStep(currentScheme.value.id, payload)
    steps.value = (await listSteps(currentScheme.value.id)) || []
    resetStepForm()
    ElMessage.success('阶梯档已保存')
  } finally {
    savingDetail.value = false
  }
}

async function onDeleteStep(row: TariffStep) {
  if (!currentScheme.value) return
  await deleteStep(currentScheme.value.id, row.id)
  steps.value = (await listSteps(currentScheme.value.id)) || []
  ElMessage.success('阶梯档已删除')
}

// ==================== 需量电价（demand） ====================

function resetDemandForm() {
  Object.assign(demandForm, { id: undefined, demandType: 'max', pricePerKw: undefined })
}

function editDemand(row: TariffDemand) {
  Object.assign(demandForm, { id: row.id, demandType: row.demandType, pricePerKw: row.pricePerKw })
}

async function onSaveDemand() {
  if (!currentScheme.value) return
  const { demandType, pricePerKw } = demandForm
  if (pricePerKw == null) {
    ElMessage.warning('请填写需量电价')
    return
  }
  if (pricePerKw < 0) {
    ElMessage.warning('需量电价不能为负')
    return
  }
  savingDetail.value = true
  try {
    const payload = { demandType, pricePerKw }
    if (demandForm.id) await updateDemand(currentScheme.value.id, demandForm.id, payload)
    else await addDemand(currentScheme.value.id, payload)
    demands.value = (await listDemands(currentScheme.value.id)) || []
    resetDemandForm()
    ElMessage.success('需量电价已保存')
  } finally {
    savingDetail.value = false
  }
}

async function onDeleteDemand(row: TariffDemand) {
  if (!currentScheme.value) return
  await deleteDemand(currentScheme.value.id, row.id)
  demands.value = (await listDemands(currentScheme.value.id)) || []
  ElMessage.success('需量电价已删除')
}
</script>

<style scoped>
.tpl-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px;
}
.tpl-card {
  border: 1px solid var(--border-base);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 128px;
}
.tpl-name {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tpl-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: auto;
  padding-top: 4px;
}
.tpl-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--text-muted);
}
.form-hint {
  color: var(--el-color-warning);
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
.period-form {
  display: flex;
  flex-wrap: wrap;
  gap: 0 8px;
}
</style>
