<template>
  <PageContainer>
    <template #title>站点管理</template>
    <template #description>储能站点档案与容量配置</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建站点</el-button>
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
      <el-table-column prop="name" label="站点名称" min-width="170" />
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] ?? row.type ?? '--' }}</template>
      </el-table-column>
      <el-table-column prop="address" label="地址" min-width="220" show-overflow-tooltip />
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
      <el-table-column label="充电定价" width="150">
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
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="openDialog(row)">编辑</el-button>
          <el-button size="small" @click="openPricing(row)">充电定价</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑站点' : '新建站点'" width="540px">
      <el-form :model="form" label-width="130px">
        <el-form-item label="名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="站点类型" required>
          <!-- 后端 SiteSaveReq @NotBlank：factory / evcs / home -->
          <el-select v-model="form.type" placeholder="选择站点类型">
            <el-option label="工商业园区" value="factory" />
            <el-option label="光储充站" value="evcs" />
            <el-option label="家庭储能" value="home" />
          </el-select>
        </el-form-item>
        <el-form-item label="地址">
          <el-input v-model="form.address" />
        </el-form-item>
        <el-form-item label="装机容量(kW)">
          <el-input-number v-model="form.capacityKw" :min="0" />
        </el-form-item>
        <el-form-item label="变压器容量(kVA)">
          <el-input-number v-model="form.transformerKva" :min="0" />
        </el-form-item>
        <el-divider content-position="left">收益测算台账（可选）</el-divider>
        <el-form-item label="初始投资额(元)">
          <el-input-number v-model="form.initialInvestment" :min="0" :controls="false" style="width: 200px" />
          <div class="ledger-tip">收益分析页的投资回收期测算；留空则该站点显示“未配置”</div>
        </el-form-item>
        <el-form-item label="光伏装机容量(kW)">
          <el-input-number v-model="form.pvCapacityKw" :min="0" :controls="false" style="width: 200px" />
          <div class="ledger-tip">AI 光伏出力预测的容量基数；留空则预测接口拒绝计算</div>
        </el-form-item>
        <el-form-item label="储能额定功率(kW)">
          <el-input-number v-model="form.storagePowerKw" :min="0" :controls="false" style="width: 200px" />
          <div class="ledger-tip">AI 调度建议的充放电功率上限；留空则建议接口拒绝计算</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="onSave">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pricingVisible" :title="`充电定价 - ${pricingSiteName}`" width="440px">
      <el-alert
        v-if="!pricingConfigured"
        type="info"
        :closable="false"
        show-icon
        title="该站点尚未配置充电定价，充电收益暂按 0 计"
        style="margin-bottom: 16px"
      />
      <el-form v-loading="pricingLoading" :model="pricingForm" label-width="130px">
        <el-form-item label="电费(元/kWh)">
          <el-input-number v-model="pricingForm.energyPrice" :min="0" :max="100" :precision="4" :step="0.1" />
        </el-form-item>
        <el-form-item label="服务费(元/kWh)">
          <el-input-number v-model="pricingForm.servicePrice" :min="0" :max="100" :precision="4" :step="0.1" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pricingVisible = false">取消</el-button>
        <el-button type="primary" :loading="pricingSaving" @click="onSavePricing">保存</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import { listSites, createSite, updateSite, deleteSite, type Site } from '@/api/site'
import { getEvcsPricing, setEvcsPricing, type EvcsPricing } from '@/api/evcs'

/** Site 已含 capacityKw/台账字段，别名保持原引用名不动 */
type SiteWithCapacity = Site

const TYPE_LABELS: Record<string, string> = {
  factory: '工商业园区',
  evcs: '光储充站',
  home: '家庭储能'
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const keyword = ref('')
const dialogVisible = ref(false)
const form = reactive<Partial<SiteWithCapacity>>({ name: '', address: '', capacityKw: 0, transformerKva: 0, status: 1 })

async function loadSites(params: { page: number; size: number }) {
  const res = (await listSites({
    pageNum: params.page,
    pageSize: params.size,
    name: keyword.value || undefined
  })) as { records?: Site[]; list?: Site[]; total?: number }
  const rows = res.records ?? res.list ?? []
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

async function onSave() {
  if (form.id) await updateSite(form.id, form)
  else await createSite(form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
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

async function onSavePricing() {
  if (pricingSiteId.value == null || pricingForm.energyPrice == null || pricingForm.servicePrice == null) {
    ElMessage.warning('请填写电费与服务费单价')
    return
  }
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
  await ElMessageBox.confirm(`确认删除站点「${row.name}」？`, '提示', { type: 'warning' })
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
