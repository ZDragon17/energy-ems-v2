<template>
  <div class="compute-page">
    <el-card shadow="never">
      <template #header>
        <div class="card-head">
          <span class="title">虚拟电表</span>
          <div class="ops">
            <el-select v-model="siteId" placeholder="选择站点" style="width: 240px" @change="onSiteChange">
              <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
            </el-select>
            <!-- 写操作按后端 @SaCheckRole(admin) 对齐 -->
            <el-button v-if="isAdmin" type="primary" :disabled="!siteId" @click="openDialog()">新建点位</el-button>
          </div>
        </div>
      </template>

      <el-table v-if="loading || sites.length" :data="points" v-loading="loading" empty-text="暂无虚拟点位">
        <el-table-column prop="code" label="编码" width="150" />
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column prop="expression" label="表达式" min-width="200" show-overflow-tooltip />
        <el-table-column prop="unit" label="单位" width="80" />
        <el-table-column label="粒度" width="80">
          <template #default="{ row }">{{ row.period === 'day' ? '日' : '小时' }}</template>
        </el-table-column>
        <el-table-column label="聚合" width="110">
          <template #default="{ row }">
            <span
              :title="row.aggregation === 'SUM'
                ? '电量类：时间段内求和'
                : '功率类：时间段内平均（仅小时粒度）'"
            >{{ row.aggregation === 'SUM' ? 'SUM · 电量' : 'AVG · 功率' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.enabled === 1 ? 'success' : 'info'">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="showCurve(row)">曲线</el-button>
            <el-button size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
            <el-button v-if="isAdmin" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else description="暂无站点，请先在资产管理中创建站点" />
      <div class="hint">表达式以 {code} 引用站点原始遥测指标（如 {load_a} + {load_b}）；缺数或除零的时段曲线留空不补 0。</div>
    </el-card>

    <!-- 新建 / 编辑 -->
    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑虚拟点位' : '新建虚拟点位'" width="540px" append-to-body>
      <el-form :model="form" :rules="rules" ref="formRef" label-width="90px">
        <el-form-item label="编码" prop="code">
          <el-input v-model="form.code" placeholder="如 total_load，表达式用 {total_load} 引用" :disabled="!!form.id" />
        </el-form-item>
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" placeholder="如 总负荷" />
        </el-form-item>
        <el-form-item label="表达式" prop="expression">
          <el-input v-model="form.expression" placeholder="如 {load_a} + {load_b}，支持 + - * / 与括号" />
        </el-form-item>
        <el-form-item label="单位">
          <el-input v-model="form.unit" placeholder="如 kW / kWh" />
        </el-form-item>
        <el-form-item label="粒度" prop="period">
          <el-select v-model="form.period" style="width: 100%">
            <el-option label="小时（逐桶输出）" value="hour" />
            <el-option label="日（先求值后按自然日 SUM 折叠）" value="day" />
          </el-select>
        </el-form-item>
        <el-form-item label="聚合" prop="aggregation">
          <el-select v-model="form.aggregation" style="width: 100%">
            <el-option label="SUM（电量类）" value="SUM" />
            <el-option label="AVG（功率类，仅小时粒度）" value="AVG" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <!-- 曲线预览 -->
    <el-dialog v-model="curveVisible" :title="`曲线 · ${curveCode}`" width="760px" append-to-body>
      <div v-loading="curveLoading" style="height: 380px">
        <div ref="chartRef" v-show="curveValues.length" style="height: 380px" />
        <el-empty
          v-if="!curveLoading && !curveValues.length"
          description="该点位当前时段暂无数据（引用缺数或除零）"
          :image-size="80"
        />
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import echarts from '@/utils/echarts'

import { listSites, type Site } from '@/api/site'
import {
  listComputedPoints,
  createComputedPoint,
  updateComputedPoint,
  deleteComputedPoint,
  getComputedPointValues,
  type ComputedPoint,
  type ComputedPointValue
} from '@/api/computedPoint'

const sites = ref<Site[]>([])
const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)
const siteId = ref(0)
const points = ref<ComputedPoint[]>([])
const loading = ref(false)
const saving = ref(false)

const dialogVisible = ref(false)
const formRef = ref<FormInstance>()
const emptyForm = () =>
  ({
    siteId: 0,
    code: '',
    name: '',
    expression: '',
    unit: '',
    period: 'hour',
    aggregation: 'SUM',
    enabled: 1
  }) as ComputedPoint
const form = ref<ComputedPoint>(emptyForm())

const rules: FormRules = {
  code: [
    { required: true, message: '请输入点位编码', trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9_.]{1,64}$/, message: '1-64 位字母/数字/下划线/点', trigger: 'blur' }
  ],
  name: [{ required: true, message: '请输入名称', trigger: 'blur' }],
  expression: [{ required: true, message: '请输入表达式', trigger: 'blur' }]
}

async function loadSites() {
  const res = await listSites({ pageNum: 1, pageSize: 200 })
  sites.value = (res.records ?? res.list ?? []) as Site[]
  if (sites.value.length && !siteId.value) {
    siteId.value = sites.value[0].id
    await load()
  }
}

async function load() {
  if (!siteId.value) return
  loading.value = true
  try {
    points.value = (await listComputedPoints(siteId.value)) || []
  } finally {
    loading.value = false
  }
}

function onSiteChange() {
  load()
}

function openDialog(row?: ComputedPoint) {
  form.value = row
    ? { ...row }
    : { ...emptyForm(), siteId: siteId.value }
  dialogVisible.value = true
}

async function save() {
  if (!formRef.value) return
  await formRef.value.validate()
  if (form.value.period === 'day' && form.value.aggregation === 'AVG') {
    ElMessage.warning('日粒度仅支持 SUM 聚合（日均值需按样本数加权，暂不提供）')
    return
  }
  saving.value = true
  try {
    if (form.value.id) {
      await updateComputedPoint(form.value.id, form.value)
    } else {
      await createComputedPoint(form.value)
    }
    ElMessage.success('已保存')
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 后端业务错误（编码重复/公式语法/越权）由 request 拦截器统一提示
  } finally {
    saving.value = false
  }
}

async function onDelete(row: ComputedPoint) {
  await ElMessageBox.confirm(`确认删除虚拟点位「${row.name}」（${row.code}）？`, '删除确认', {
    type: 'warning',
    confirmButtonText: '删除',
    cancelButtonText: '取消'
  })
  await deleteComputedPoint(row.id!)
  ElMessage.success('已删除')
  await load()
}

// ---- 曲线预览 ----
const curveVisible = ref(false)
const curveCode = ref('')
const curveLoading = ref(false)
const curveValues = ref<ComputedPointValue[]>([])
const chartRef = ref<HTMLDivElement>()
let chart: echarts.ECharts | null = null

async function showCurve(row: ComputedPoint) {
  curveCode.value = row.code
  curveValues.value = []
  curveVisible.value = true
  curveLoading.value = true
  try {
    const values = (await getComputedPointValues(siteId.value, row.code)) || []
    curveValues.value = values
    if (!values.length) return
    await nextTick()
    const isDay = row.period === 'day'
    const fmt = (t: string) => {
      const d = new Date(t)
      return isDay
        ? `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
        : `${String(d.getHours()).padStart(2, '0')}:00`
    }
    chart?.dispose()
    chart = echarts.init(chartRef.value!)
    chart.setOption({
      tooltip: { trigger: 'axis' },
      grid: { left: 50, right: 20, top: 20, bottom: 30 },
      xAxis: { type: 'category', data: values.map((v) => fmt(v.time)) },
      yAxis: { type: 'value', name: row.unit || '' },
      series: [
        {
          type: 'line',
          data: values.map((v) => (v.value == null ? null : v.value)),
          connectNulls: false,
          symbol: 'none',
          lineStyle: { width: 2 },
          areaStyle: { opacity: 0.08 }
        }
      ]
    })
    chart.resize()
  } catch {
    // F-8 双弹清理：getComputedPointValues 走 axios 拦截器已统一弹错，这里只收敛 loading 态
  } finally {
    curveLoading.value = false
  }
}

function onChartResize() {
  chart?.resize()
}

onBeforeUnmount(() => {
  window.removeEventListener('resize', onChartResize)
  chart?.dispose()
  chart = null
})

onMounted(() => {
  loadSites()
})
</script>

<style scoped>
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.card-head .title {
  font-weight: 600;
}
.ops {
  display: flex;
  gap: 10px;
}
.hint {
  margin-top: 10px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
