<template>
  <PageContainer>
    <template #title>产品物模型</template>
    <template #description>
      平台共享产品目录（协议/物模型编解码资产，各租户设备接入向导选用）· 维护仅超级管理员
    </template>
    <template #actions>
      <el-button v-if="canManage" type="primary" @click="openProductDialog()">新建产品</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadProducts" :default-page-size="20">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="产品名称" min-width="150" />
      <el-table-column prop="category" label="类型" width="120">
        <template #default="{ row }">{{ typeName(row.typeId) || row.category }}</template>
      </el-table-column>
      <el-table-column prop="manufacturer" label="厂商" min-width="130" />
      <el-table-column prop="model" label="型号" min-width="130" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.status === 1 ? 'enabled' : 'disabled'" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="420" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openThingModel(row)">物模型</el-button>
          <el-button link type="primary" @click="openRegisterMap(row)">寄存器映射</el-button>
          <el-button link type="primary" @click="openSunSpecMap(row)">SunSpec 点位</el-button>
          <template v-if="canManage">
            <el-button link type="primary" @click="openDerive(row)">派生同类</el-button>
            <el-button link type="primary" @click="openImport(row)">一键导入</el-button>
            <el-button link type="primary" @click="openProductDialog(row)">编辑</el-button>
            <el-button link type="danger" @click="onDeleteProduct(row)">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 产品新建/编辑（记录表单 → 右侧抽屉；物模型/寄存器映射等工作台面保留对话框） -->
    <FormDrawer
      v-model="productVisible"
      :title="productForm.id ? '编辑产品' : '新建产品'"
      :size="560"
      :loading="savingProduct"
      @submit="onSaveProduct"
    >
      <el-form :model="productForm" label-position="top">
        <el-form-item label="设备类型" required>
          <!-- V65 维度化：从设备类型字典选（admin/device-types 维护）；category 由后端反解盖章 -->
          <el-select v-model="productForm.typeId" placeholder="选择设备类型" style="width: 100%" @change="onTypePicked">
            <el-option v-for="t in deviceTypes" :key="t.id" :label="t.name" :value="t.id" :disabled="t.enabled !== 1" />
          </el-select>
        </el-form-item>
        <el-form-item label="厂商品牌" required>
          <!-- V65 维度化：从厂商字典选（admin/manufacturers 维护）；manufacturer 名由后端反解盖章 -->
          <el-select v-model="productForm.manufacturerId" filterable placeholder="选择厂商品牌" style="width: 100%">
            <el-option v-for="m in manufacturers" :key="m.id" :label="m.name" :value="m.id" :disabled="m.enabled !== 1" />
          </el-select>
        </el-form-item>
        <el-form-item label="产品名称" required>
          <el-input v-model="productForm.name" placeholder="如 华为 SUN2000-50KTL" />
        </el-form-item>
        <el-form-item label="型号">
          <el-input v-model="productForm.model" />
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="productForm.status" :active-value="1" :inactive-value="0" active-text="启用" />
        </el-form-item>
        <el-form-item label="物模型 JSON">
          <el-input
            v-model="productForm.thingModelJson"
            type="textarea"
            :rows="5"
            placeholder='可选，如 {"properties":[...]}；也可创建后在「物模型」里发布'
            spellcheck="false"
          />
        </el-form-item>
      </el-form>
    </FormDrawer>

    <!-- 物模型编辑与版本历史 -->
    <el-dialog
      v-model="modelVisible"
      :title="`物模型 - ${current?.name ?? ''}`"
      width="920px"
      top="4vh"
      :close-on-click-modal="false"
    >
      <div class="model-meta">
        <span>
          当前生效版本：<b>{{ currentVersion ? `v${currentVersion.versionNo}` : '未发布' }}</b>
        </span>
        <span v-if="currentVersion" class="model-meta-sub">{{ fmtTime(currentVersion.createTime, true) }} 发布</span>
        <el-tag v-if="draftDirty" size="small" type="warning">草稿有未发布修改</el-tag>
        <el-tag v-else-if="currentVersion" size="small" type="success">草稿与当前版本一致</el-tag>
      </div>
      <ThingModelEditor ref="editorRef" v-model="draftJson" />
      <div class="model-actions">
        <el-checkbox v-model="force">强制发布（存在不兼容变更时）</el-checkbox>
        <el-button @click="doValidate">校验</el-button>
        <el-button type="primary" :loading="publishing" @click="doPublish">发布新版本</el-button>
      </div>
      <el-divider content-position="left">版本历史</el-divider>
      <el-table :data="versions" size="small" border max-height="240">
        <el-table-column prop="versionNo" label="版本" width="70">
          <template #default="{ row }">v{{ row.versionNo }}</template>
        </el-table-column>
        <el-table-column label="发布时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
        </el-table-column>
        <el-table-column prop="compatNote" label="兼容性说明" min-width="220">
          <template #default="{ row }">{{ row.compatNote || '兼容发布' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button link type="primary" @click="viewSnapshot(row)">查看快照</el-button>
            <el-button link type="primary" @click="loadVersion(row)">载入</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- 历史版本只读快照 -->
    <el-dialog v-model="snapshotVisible" :title="snapshotTitle" width="920px" top="6vh" append-to-body>
      <ThingModelEditor v-model="snapshotJson" readonly />
    </el-dialog>

    <!-- 寄存器映射编辑 -->
    <el-dialog v-model="mapVisible" :title="`寄存器映射 - ${current?.name ?? ''}`" width="720px" top="6vh">
      <el-table :data="registers" size="small" border>
        <el-table-column label="指标名" min-width="140">
          <template #default="{ row }">
            <el-input v-model="row.metric" placeholder="如 activePower" />
          </template>
        </el-table-column>
        <el-table-column label="寄存器地址(4xxxx)" width="160">
          <template #default="{ row }">
            <el-input-number
              v-model="row.registerAddr"
              :min="1"
              :max="65535"
              controls-position="right"
              placeholder="如 40001（4xxxx 保持寄存器编号，下发自动换算 0 基址）"
              style="width: 130px"
            />
          </template>
        </el-table-column>
        <el-table-column label="类型" width="140">
          <template #default="{ row }">
            <el-select v-model="row.registerType" placeholder="请选择" style="width: 110px">
              <el-option label="holding" value="holding" />
              <el-option label="input" value="input" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="缩放(10^-n)" width="140">
          <template #default="{ row }">
            <el-input-number
              v-model="row.scale"
              :min="0"
              :max="6"
              controls-position="right"
              placeholder="0~6"
              style="width: 110px"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ $index }">
            <el-button link type="danger" @click="registers.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="model-actions">
        <el-button @click="registers.push({ metric: '', registerAddr: undefined, registerType: '', scale: undefined })">
          添加映射
        </el-button>
        <el-button type="primary" :loading="savingMap" @click="doSaveRegisterMap">保存映射</el-button>
      </div>
    </el-dialog>

    <!-- SunSpec 模型点位映射（后端 V89/V90，按当前版本读写） -->
    <el-dialog v-model="sunSpecVisible" :title="`SunSpec 点位映射 - ${current?.name ?? ''}`" width="760px" top="6vh">
      <div class="model-meta">
        按官方模型定义的点位名映射；模型定义与运行时 sunssf 由后端自动解析。
      </div>
      <el-table :data="sunSpecRows" size="small" border>
        <el-table-column label="模型ID" width="110">
          <template #default="{ row }">
            <el-input-number v-model="row.modelId" :min="1" controls-position="right" style="width: 90px" />
          </template>
        </el-table-column>
        <el-table-column label="官方点位名" min-width="140">
          <template #default="{ row }"><el-input v-model="row.pointName" placeholder="如 W / Hz / WH" /></template>
        </el-table-column>
        <el-table-column label="项目 metric" min-width="150">
          <template #default="{ row }"><el-input v-model="row.metric" placeholder="如 activePower" /></template>
        </el-table-column>
        <el-table-column label="量纲倍率(10^n)" width="150">
          <template #default="{ row }">
            <el-input-number v-model="row.unitScale" :min="-10" :max="10" controls-position="right" style="width: 120px" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ $index }">
            <el-button link type="danger" @click="sunSpecRows.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="model-actions">
        <el-button @click="sunSpecRows.push({ modelId: 103, pointName: '', metric: '', unitScale: 0 })">添加点位</el-button>
        <el-button type="primary" :loading="savingSunSpec" @click="doSaveSunSpec">保存映射</el-button>
      </div>
    </el-dialog>

    <!-- 同类设备派生 -->
    <el-dialog v-model="deriveVisible" :title="`派生同类产品 - ${current?.name ?? ''}`" width="520px">
      <el-form :model="deriveForm" label-position="top">
        <el-form-item label="源版本" required>
          <el-select v-model="deriveForm.versionNo" style="width: 100%">
            <el-option v-for="v in deriveVersions" :key="v.versionNo" :label="`v${v.versionNo}`" :value="v.versionNo" />
          </el-select>
        </el-form-item>
        <el-form-item label="新产品名称" required>
          <el-input v-model="deriveForm.name" placeholder="如 华为 SUN2000-50KTL（站点B）" />
        </el-form-item>
        <el-form-item label="厂商（留空继承）"><el-input v-model="deriveForm.manufacturer" /></el-form-item>
        <el-form-item label="型号（留空继承）"><el-input v-model="deriveForm.model" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="deriveVisible = false">取消</el-button>
        <el-button type="primary" :loading="deriving" @click="doDerive">派生</el-button>
      </template>
    </el-dialog>

    <!-- 物模型 + 两套映射一键导入 -->
    <el-dialog v-model="importVisible" :title="`一键导入 - ${current?.name ?? ''}`" width="760px" top="5vh">
      <div class="model-meta">一次提交物模型与两套点位映射；发布为新产品版本。JSON 解析失败会在后端直接拒绝。</div>
      <el-form label-position="top">
        <el-form-item label="物模型 JSON">
          <el-input v-model="importForm.modelJson" type="textarea" :rows="6" spellcheck="false" />
        </el-form-item>
        <el-form-item label="Modbus 寄存器映射 JSON 数组（可空）">
          <el-input v-model="importForm.registerMaps" type="textarea" :rows="3" spellcheck="false" />
        </el-form-item>
        <el-form-item label="SunSpec 点位映射 JSON 数组（可空）">
          <el-input v-model="importForm.sunSpecMaps" type="textarea" :rows="3" spellcheck="false" />
        </el-form-item>
        <el-form-item><el-checkbox v-model="importForm.force">跳过一致性校验强制导入</el-checkbox></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="doImport">导入并发布</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import type { VNode } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import ThingModelEditor from '@/components/ThingModelEditor.vue'
import { fmtTime } from '@/utils/format'
import { useUserStore } from '@/stores/user'
import {
  diffModels,
  isDiffEmpty,
  parseThingModel,
  serializeThingModel,
  validateThingModelDraft,
  type ModelDiff,
  type SectionDiff,
  type ThingModel
} from '@/utils/thingModel'
import {
  checkThingModelConsistency,
  createProduct,
  deleteProduct,
  deriveProduct,
  getRegisterMap,
  getSunSpecMap,
  importThingModel,
  listDeviceTypes,
  listManufacturers,
  listProducts,
  listThingModelVersions,
  publishThingModel,
  saveRegisterMap,
  saveSunSpecMap,
  updateProduct,
  validateThingModel,
  type DeviceType,
  type Manufacturer,
  type ProductTemplate,
  type RegisterMap,
  type SunSpecPointMap,
  type ThingModelVersion
} from '@/api/product'

const tableRef = ref<InstanceType<typeof ProTable>>()
const current = ref<ProductTemplate | null>(null)
// 产品目录是平台协议资产：维护（新建/编辑/删除/发布/寄存器写入）仅超管（后端角色门+模块门双层）
// ——写按钮按身份显隐，租户账号深链进本页只见只读面（所见即所得）
const userStore = useUserStore()
const canManage = computed(() => userStore.isSuperAdmin)

const modelVisible = ref(false)
const draftJson = ref('')
/** 打开弹窗/发布成功时的草稿基线，用于"草稿有未发布修改"标记 */
const baselineJson = ref('')
const force = ref(false)
const publishing = ref(false)
const versions = ref<ThingModelVersion[]>([])
const editorRef = ref<InstanceType<typeof ThingModelEditor>>()

const snapshotVisible = ref(false)
const snapshotTitle = ref('')
const snapshotJson = ref('')

const EMPTY_MODEL: ThingModel = { properties: [], functions: [], events: [] }
const currentVersion = computed(() => versions.value[0] ?? null)
const draftDirty = computed(() => draftJson.value !== baselineJson.value)

const mapVisible = ref(false)
const registers = ref<RegisterMap[]>([])
const savingMap = ref(false)

const sunSpecVisible = ref(false)
const sunSpecRows = ref<SunSpecPointMap[]>([])
const savingSunSpec = ref(false)

const deriveVisible = ref(false)
const deriveVersions = ref<ThingModelVersion[]>([])
const deriveForm = ref({ versionNo: 1, name: '', manufacturer: '', model: '' })
const deriving = ref(false)

const importVisible = ref(false)
const importForm = ref({ modelJson: '', registerMaps: '', sunSpecMaps: '', force: false })
const importing = ref(false)

const productVisible = ref(false)
const savingProduct = ref(false)
const productForm = ref<Partial<ProductTemplate>>({})

/** V65 维度化：设备类型/厂商字典（产品表单联动选型；管理入口 admin/device-types、admin/manufacturers） */
const deviceTypes = ref<DeviceType[]>([])
const manufacturers = ref<Manufacturer[]>([])

onMounted(async () => {
  try {
    ;[deviceTypes.value, manufacturers.value] = await Promise.all([listDeviceTypes(true), listManufacturers(true)])
  } catch {
    /* 字典拉取失败：表单下拉空态，request 层已提示 */
  }
})

function onTypePicked() { /* 类型选择后 category 由后端反解盖章，前端无需联动 */ }

/** 产品行 → 类型显示名（字典反查；未回填外键的历史行走 category 原文） */
function typeName(typeId?: number): string {
  return deviceTypes.value.find((t) => t.id === typeId)?.name ?? ''
}

/** 缓存全量产品列表：品类字典与分页共用 */
const tableRows = ref<ProductTemplate[]>([])

/** 产品模板为小表（非分页接口），整表返回后本地交给 ProTable 管理分页壳 */
async function loadProducts(params: { page: number; size: number }) {
  const all = (await listProducts()) || []
  tableRows.value = all
  const from = (params.page - 1) * params.size
  return { records: all.slice(from, from + params.size), total: all.length }
}

function openProductDialog(row?: ProductTemplate) {
  productForm.value = row
    ? { ...row }
    : { id: undefined, category: '', name: '', manufacturer: '', model: '', thingModelJson: '', status: 1 }
  productVisible.value = true
}

async function onSaveProduct() {
  const f = productForm.value
  if (!f.typeId || !f.manufacturerId || !f.name?.trim()) {
    ElMessage.warning('设备类型、厂商品牌与产品名称不能为空')
    return
  }
  savingProduct.value = true
  try {
    if (f.id) await updateProduct(f.id, f)
    else await createProduct(f)
    ElMessage.success('保存成功')
    productVisible.value = false
    tableRef.value?.reload()
  } finally {
    savingProduct.value = false
  }
}

async function onDeleteProduct(row: ProductTemplate) {
  await ElMessageBox.confirm(`确认删除产品「${row.name}」？已接入该产品的设备不受影响，但无法再按此模板接入新设备。`, '提示', {
    type: 'warning'
  })
  await deleteProduct(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}

async function openThingModel(row: ProductTemplate) {
  current.value = row
  modelVisible.value = true
  draftJson.value = row.thingModelJson || ''
  baselineJson.value = draftJson.value
  versions.value = (await listThingModelVersions(row.id)) || []
}

async function doValidate() {
  if (!current.value) return
  const json = editorRef.value?.getJson()
  if (!json) return
  await validateThingModel(current.value.id, json)
  ElMessage.success('物模型结构校验通过')
}

async function doPublish() {
  if (!current.value) return
  const json = editorRef.value?.getJson()
  if (!json) return
  const draft = parseThingModel(json)
  if (!draft.ok) return
  const { errors, warnings } = validateThingModelDraft(draft.model)
  if (errors.length) {
    ElMessage.error(errors.join('；'))
    return
  }
  const prevParsed = currentVersion.value
    ? parseThingModel(currentVersion.value.modelJson)
    : { ok: true as const, model: EMPTY_MODEL }
  const prevModel = prevParsed.ok ? prevParsed.model : EMPTY_MODEL
  if (serializeThingModel(prevModel) === serializeThingModel(draft.model)) {
    ElMessage.info('草稿与当前生效版本一致，无需发布')
    return
  }
  const diff = diffModels(prevModel, draft.model)
  try {
    await ElMessageBox.confirm(diffMessage(diff, warnings), '发布确认', {
      type: 'warning',
      confirmButtonText: '确认发布',
      cancelButtonText: '取消'
    })
  } catch {
    return // 复审 P2-5：取消分支显式返回，避免 unhandled rejection
  }
  publishing.value = true
  try {
    await publishThingModel(current.value.id, { modelJson: json, force: force.value })
    ElMessage.success('发布成功')
    versions.value = (await listThingModelVersions(current.value.id)) || []
    baselineJson.value = json
  } finally {
    publishing.value = false
  }
}

/** 发布二次确认的变化清单：新增/删除/修改的指标逐项列出 */
function diffMessage(diff: ModelDiff, warnings: string[]): VNode {
  const lines: VNode[] = [h('p', { style: 'margin:0 0 8px' }, '本次发布相比当前生效版本的变化：')]
  const sections: [string, SectionDiff][] = [
    ['属性', diff.properties],
    ['功能', diff.functions],
    ['事件', diff.events]
  ]
  for (const [label, d] of sections) {
    const parts: string[] = []
    if (d.added.length) parts.push(`新增 ${d.added.length} 项：${d.added.join('、')}`)
    if (d.removed.length) parts.push(`删除 ${d.removed.length} 项：${d.removed.join('、')}`)
    if (d.changed.length) parts.push(`修改 ${d.changed.length} 项：${d.changed.join('、')}`)
    if (parts.length) lines.push(h('p', { style: 'margin:0 0 4px' }, `${label}：${parts.join('；')}`))
  }
  // 复审 P2-4：除纯顺序调整外，unit 清空→省略等序列化规范化差异也落入此分支，措辞须覆盖
  if (isDiffEmpty(diff)) lines.push(h('p', { style: 'margin:0 0 4px' }, '无指标级变化（仅字段格式或顺序调整）'))
  for (const w of warnings) {
    lines.push(h('p', { style: 'margin:4px 0 0;color:#d97706' }, w))
  }
  return h('div', lines)
}

function viewSnapshot(row: ThingModelVersion) {
  snapshotTitle.value = `版本快照 - v${row.versionNo}`
  snapshotJson.value = row.modelJson
  snapshotVisible.value = true
}

function loadVersion(row: ThingModelVersion) {
  draftJson.value = row.modelJson
}

async function openRegisterMap(row: ProductTemplate) {
  current.value = row
  mapVisible.value = true
  registers.value = (await getRegisterMap(row.id)) || []
}

async function doSaveRegisterMap() {
  if (!current.value) return
  for (const r of registers.value) {
    if (!r.metric.trim()) {
      ElMessage.warning('指标名不能为空')
      return
    }
    if (!r.registerAddr || r.registerAddr < 1 || r.registerAddr > 65535) {
      ElMessage.warning(`指标「${r.metric}」的寄存器地址须为 1~65535 内的整数`)
      return
    }
    if (!r.registerType) {
      ElMessage.warning(`指标「${r.metric}」的寄存器类型不能为空`)
      return
    }
    if (r.scale === undefined || r.scale === null) {
      ElMessage.warning(`指标「${r.metric}」的缩放位数不能为空`)
      return
    }
  }
  // 地址重复前端先拦（复审 P2-2）：后端只报"地址重复"不带行号，多行时难定位
  const seenAddr = new Map<number, string>()
  for (const r of registers.value) {
    const prev = seenAddr.get(r.registerAddr!)
    if (prev !== undefined) {
      ElMessage.warning(`寄存器地址 ${r.registerAddr} 重复：「${prev}」与「${r.metric}」都映射到它`)
      return
    }
    seenAddr.set(r.registerAddr!, r.metric)
  }
  savingMap.value = true
  try {
    registers.value = (await saveRegisterMap(current.value.id, registers.value)) || []
    ElMessage.success('寄存器映射已保存（5 分钟内生效到设备解码）')
  } finally {
    savingMap.value = false
  }
}

async function openSunSpecMap(row: ProductTemplate) {
  current.value = row
  sunSpecRows.value = (await getSunSpecMap(row.id)) || []
  sunSpecVisible.value = true
}

async function doSaveSunSpec() {
  if (!current.value) return
  for (const r of sunSpecRows.value) {
    if (!r.pointName?.trim() || !r.metric?.trim()) {
      ElMessage.warning('官方点位名与项目 metric 均不能为空')
      return
    }
    if (!Number.isInteger(r.modelId) || r.modelId <= 0) {
      ElMessage.warning('模型 ID 必须为正整数')
      return
    }
  }
  savingSunSpec.value = true
  try {
    sunSpecRows.value = (await saveSunSpecMap(current.value.id, sunSpecRows.value)) || []
    ElMessage.success('SunSpec 点位映射已保存')
  } finally {
    savingSunSpec.value = false
  }
}

async function openDerive(row: ProductTemplate) {
  current.value = row
  deriveVersions.value = await listThingModelVersions(row.id)
  deriveForm.value = {
    versionNo: deriveVersions.value[0]?.versionNo ?? 1,
    name: `${row.name}（副本）`,
    manufacturer: '',
    model: ''
  }
  deriveVisible.value = true
}

async function doDerive() {
  if (!current.value) return
  if (!deriveForm.value.name.trim()) {
    ElMessage.warning('新产品名称不能为空')
    return
  }
  deriving.value = true
  try {
    const child = await deriveProduct({
      parentId: current.value.id,
      versionNo: deriveForm.value.versionNo,
      name: deriveForm.value.name,
      manufacturer: deriveForm.value.manufacturer || undefined,
      model: deriveForm.value.model || undefined
    })
    ElMessage.success(`已派生产品 #${child.id}`)
    deriveVisible.value = false
    tableRef.value?.reload?.()
  } finally {
    deriving.value = false
  }
}

function openImport(row: ProductTemplate) {
  current.value = row
  importForm.value = {
    modelJson: row.thingModelJson || '',
    registerMaps: '',
    sunSpecMaps: '',
    force: false
  }
  importVisible.value = true
}

function parseJsonArray(text: string, label: string): unknown[] | null {
  if (!text?.trim()) return []
  try {
    const parsed = JSON.parse(text)
    if (!Array.isArray(parsed)) {
      ElMessage.warning(`${label} 必须是 JSON 数组`)
      return null
    }
    return parsed
  } catch {
    ElMessage.warning(`${label} 不是合法 JSON`)
    return null
  }
}

async function doImport() {
  if (!current.value) return
  const registersJson = parseJsonArray(importForm.value.registerMaps, '寄存器映射')
  const sunSpecJson = parseJsonArray(importForm.value.sunSpecMaps, 'SunSpec 映射')
  if (registersJson === null || sunSpecJson === null) return

  importing.value = true
  try {
    if (!importForm.value.force) {
      const issues = await checkThingModelConsistency(current.value.id, importForm.value.modelJson)
      if (issues?.length) {
        ElMessage.warning(`一致性预检未通过：${issues.join('；')}；可勾选强制导入`)
        return
      }
    }
    const version = await importThingModel(current.value.id, {
      modelJson: importForm.value.modelJson,
      registerMaps: registersJson as RegisterMap[],
      sunSpecMaps: sunSpecJson as SunSpecPointMap[],
      force: importForm.value.force
    })
    ElMessage.success(`导入并发布 v${version.versionNo}`)
    importVisible.value = false
    tableRef.value?.reload?.()
  } finally {
    importing.value = false
  }
}
</script>

<style scoped>
.model-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  font-size: 13px;
  color: var(--text-primary);
}
.model-meta-sub {
  color: var(--text-secondary);
}
.model-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin: 12px 0;
}
</style>
