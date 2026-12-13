<template>
  <PageContainer>
    <template #title>电价方案模板</template>
    <template #description>平台维护的标准电价方案模板，客户在「电价方案」页参考并一键引用为站点方案</template>
    <template #actions>
      <el-button type="primary" @click="openTemplateDialog()">新建模板</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadTemplates">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="模板名称" min-width="200" />
      <el-table-column label="计费模式" width="110">
        <template #default="{ row }">
          <el-tag :type="MODE_TYPE[row.mode] ?? 'info'" disable-transitions>
            {{ MODE_LABELS[row.mode] ?? row.mode }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="生效日期" width="120">
        <template #default="{ row }">{{ row.effectiveDate || '长期有效' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openDetails(row)">费率明细</el-button>
          <el-button size="small" link type="primary" @click="openTemplateDialog(row)">编辑</el-button>
          <el-button size="small" link type="danger" @click="onDeleteTemplate(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 模板新建/编辑（不绑站点） -->
    <FormDrawer
      v-model="schemeVisible"
      :title="form.id ? '编辑模板' : '新建模板'"
      :size="480"
      :loading="savingScheme"
      @submit="onSaveTemplate"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="模板名称" required>
          <el-input v-model="form.name" placeholder="如 2026 冬季峰谷电价模板" />
        </el-form-item>
        <el-form-item label="计费模式" required>
          <el-select v-model="form.mode" style="width: 100%">
            <el-option label="分时（TOU 时段电价）" value="tou" />
            <el-option label="阶梯（按电量档位）" value="stepped" />
            <el-option label="需量（按最大需量）" value="demand" />
          </el-select>
          <div v-if="form.mode && form.mode !== 'tou'" class="form-hint">
            保存后点「费率明细」维护{{ form.mode === 'stepped' ? '阶梯档位' : '需量单价' }}
          </div>
        </el-form-item>
        <el-form-item label="生效日期">
          <el-date-picker v-model="form.effectiveDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
      </el-form>
    </FormDrawer>

    <!-- 费率明细：按模板模式展示对应明细表（时段/阶梯档/需量价） -->
    <el-dialog v-model="detailVisible" :title="`费率明细 - ${currentScheme?.name ?? ''}`" width="720px">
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
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button link type="danger" @click="onDeletePeriod(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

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
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button link type="primary" @click="editStep(row)">编辑</el-button>
              <el-button link type="danger" @click="onDeleteStep(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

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
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button link type="primary" @click="editDemand(row)">编辑</el-button>
              <el-button link type="danger" @click="onDeleteDemand(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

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
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtClock } from '@/utils/format'
import {
  listTariffTemplates,
  createTariffTemplate,
  updateTariffTemplate,
  deleteTariffTemplate,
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
  type TariffDemand
} from '@/api/tariffScheme'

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

const schemeVisible = ref(false)
const form = reactive<Partial<TariffScheme>>({})

const detailVisible = ref(false)
const currentScheme = ref<TariffScheme | null>(null)
const periods = ref<TariffTouPeriod[]>([])
const steps = ref<TariffStep[]>([])
const demands = ref<TariffDemand[]>([])
const addingPeriod = ref(false)
const savingDetail = ref(false)
const periodForm = reactive({ periodType: 'peak', startTime: '', endTime: '', price: undefined as number | undefined })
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
  tableRef.value?.reload()
})

/** 后端模板接口返回裸数组：客户端切片 */
async function loadTemplates(params: { page: number; size: number }) {
  const all = (await listTariffTemplates()) || []
  const from = (params.page - 1) * params.size
  return { records: all.slice(from, from + params.size), total: all.length }
}

const savingScheme = ref(false)
function openTemplateDialog(t?: TariffScheme) {
  if (t) {
    Object.assign(form, t)
  } else {
    Object.assign(form, { id: undefined, name: '', mode: 'tou', effectiveDate: undefined })
  }
  schemeVisible.value = true
}

async function onSaveTemplate() {
  if (!form.name || !form.mode) {
    ElMessage.warning('请填写模板名称与计费模式')
    return
  }
  savingScheme.value = true
  try {
    if (form.id) await updateTariffTemplate(form.id, form)
    else await createTariffTemplate(form)
  } finally {
    savingScheme.value = false
  }
  ElMessage.success('保存成功')
  schemeVisible.value = false
  tableRef.value?.reload()
}

async function onDeleteTemplate(t: TariffScheme) {
  await ElMessageBox.confirm(`确认删除平台模板「${t.name}」？客户已引用的站点方案不受影响。`, '提示', {
    type: 'warning'
  })
  await deleteTariffTemplate(t.id)
  ElMessage.success('模板已删除')
  tableRef.value?.reload()
}

/** 打开费率明细：按模板模式拉对应明细表 */
async function openDetails(row: TariffScheme) {
  currentScheme.value = row
  detailVisible.value = true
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
