<template>
  <ChartCard
    title="虚拟点位"
    :subtitle="activeUnit ? `单位：${activeUnit}` : '站点级派生指标（虚拟电表）'"
    :loading="values.loading.value"
    :error="values.error.value"
    :empty="empty"
    :option="option"
    height="320px"
    @retry="values.reload"
  >
    <template #extra>
      <el-select v-model="siteId" size="small" placeholder="站点" style="width: 170px" @change="onSiteChange">
        <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
      </el-select>
      <el-select
        v-model="code"
        size="small"
        placeholder="点位"
        style="width: 170px; margin-left: 8px"
        :disabled="!points.length"
        @change="values.reload"
      >
        <el-option
          v-for="p in points"
          :key="p.code"
          :label="`${p.name} (${p.code})${p.enabled === 1 ? '' : ' · 停用'}`"
          :value="p.code"
          :disabled="p.enabled !== 1"
        />
      </el-select>
      <el-button size="small" text type="primary" style="margin-left: 8px" @click="managerVisible = true">
        管理
      </el-button>
    </template>
  </ChartCard>

  <!-- 管理弹窗：列表 + 新建/编辑（写操作归 admin，后端模块规则拦截） -->
  <el-dialog v-model="managerVisible" title="虚拟点位管理" width="720px" append-to-body>
    <el-table :data="points" size="small" empty-text="该站点暂无虚拟点位">
      <el-table-column prop="code" label="编码" width="130" />
      <el-table-column prop="name" label="名称" min-width="120" />
      <el-table-column prop="expression" label="公式" min-width="180" show-overflow-tooltip />
      <el-table-column label="粒度" width="90">
        <template #default="{ row }">{{ row.period === 'day' ? '按日' : '按小时' }}</template>
      </el-table-column>
      <el-table-column prop="unit" label="单位" width="70" />
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button size="small" text type="primary" @click="openForm(row)">编辑</el-button>
          <el-button size="small" text type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button @click="managerVisible = false">关闭</el-button>
      <el-button type="primary" :disabled="!siteId" @click="openForm(null)">新建点位</el-button>
    </template>
  </el-dialog>

  <FormDrawer v-model="formVisible" :title="form.id ? '编辑虚拟点位' : '新建虚拟点位'" size="480px" :loading="saving" @submit="onSave">
    <el-form :model="form" label-width="92px">
      <el-form-item label="编码" required>
        <el-input v-model="form.code" placeholder="如 D_total（站点内唯一）" :disabled="!!form.id" />
      </el-form-item>
      <el-form-item label="名称" required>
        <el-input v-model="form.name" placeholder="如 全厂总用电" />
      </el-form-item>
      <el-form-item label="公式" required>
        <el-input v-model="form.expression" placeholder="如 {importKwh_1}+{importKwh_2}" />
        <div class="formula-hint">
          仅支持数字、+ - * /、括号与 {指标编码} 引用；引用缺数的时段曲线留空不补 0
        </div>
      </el-form-item>
      <el-form-item label="单位">
        <el-input v-model="form.unit" placeholder="如 kWh / kW" style="width: 140px" />
      </el-form-item>
      <el-form-item label="粒度" required>
        <el-radio-group v-model="form.period">
          <el-radio-button value="hour">按小时</el-radio-button>
          <el-radio-button value="day">按日</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="聚合" required>
        <el-radio-group v-model="form.aggregation" :disabled="form.period === 'day'">
          <el-radio-button value="SUM">求和（电量类）</el-radio-button>
          <el-radio-button value="AVG">平均（功率类）</el-radio-button>
        </el-radio-group>
        <div v-if="form.period === 'day'" class="formula-hint">按日粒度仅支持求和（日均值需样本加权，暂不提供）</div>
      </el-form-item>
      <el-form-item label="启用">
        <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
      </el-form-item>
    </el-form>
  </FormDrawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import ChartCard from '@/components/ChartCard.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { usePageData } from '@/composables/usePageData'
import { lineChartBase } from '@/utils/chartTheme'
import { listSites, type Site } from '@/api/site'
import {
  listComputedPoints,
  createComputedPoint,
  updateComputedPoint,
  deleteComputedPoint,
  getComputedPointValues,
  type ComputedPoint
} from '@/api/computedPoint'

const sites = ref<Site[]>([])
const siteId = ref<number>()
const code = ref('')
const managerVisible = ref(false)
const formVisible = ref(false)
const saving = ref(false)

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length && !siteId.value) {
      siteId.value = rows[0].id
    }
  })
  .catch(() => { /* 站点加载失败：卡片空态 */ })

const points = ref<ComputedPoint[]>([])
const pointsLoading = ref(false)

async function loadPoints() {
  if (!siteId.value) {
    points.value = []
    return
  }
  pointsLoading.value = true
  try {
    points.value = (await listComputedPoints(siteId.value)) ?? []
    if (!points.value.some((p) => p.code === code.value)) {
      code.value = points.value[0]?.code ?? ''
    }
    values.reload()
  } finally {
    pointsLoading.value = false
  }
}

function onSiteChange() {
  code.value = ''
  void loadPoints()
}

watch(siteId, (v, old) => {
  if (v && v !== old) void loadPoints()
})

const values = usePageData(() =>
  siteId.value && code.value
    ? getComputedPointValues(siteId.value, code.value)
    : Promise.resolve([])
)

const activePoint = computed(() => points.value.find((p) => p.code === code.value))
const activeUnit = computed(() => activePoint.value?.unit || '')

const empty = computed(() => !(values.data.value ?? []).some((v) => v.value != null))

const option = computed(() => {
  const rows = values.data.value ?? []
  const isDay = activePoint.value?.period === 'day'
  return lineChartBase(
    rows.map((v) => (isDay ? v.time.slice(0, 10) : v.time.slice(11, 16))),
    [
      {
        name: activePoint.value?.name || code.value,
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 4,
        connectNulls: false,
        data: rows.map((v) => v.value)
      }
    ]
  )
})

// ---- 管理表单 ----
const form = ref<ComputedPoint>({
  siteId: 0,
  code: '',
  name: '',
  expression: '',
  unit: '',
  period: 'hour',
  aggregation: 'SUM',
  enabled: 1
})

function openForm(row: ComputedPoint | null) {
  form.value = row
    ? { ...row }
    : { siteId: siteId.value ?? 0, code: '', name: '', expression: '', unit: '', period: 'hour', aggregation: 'SUM', enabled: 1 }
  formVisible.value = true
}

async function onSave() {
  saving.value = true
  try {
    if (form.value.id) {
      await updateComputedPoint(form.value.id, form.value)
      ElMessage.success('已保存')
    } else {
      await createComputedPoint(form.value)
      ElMessage.success('已创建')
    }
    formVisible.value = false
    await loadPoints()
  } finally {
    saving.value = false
  }
}

async function onDelete(row: ComputedPoint) {
  await ElMessageBox.confirm(`删除虚拟点位「${row.name}」？`, '确认', { type: 'warning' })
  await deleteComputedPoint(row.id!)
  ElMessage.success('已删除')
  await loadPoints()
}

defineExpose({ loadPoints })
</script>

<style scoped>
.formula-hint {
  font-size: 12px;
  color: var(--text-secondary, #909399);
  line-height: 1.4;
  margin-top: 4px;
}
</style>
