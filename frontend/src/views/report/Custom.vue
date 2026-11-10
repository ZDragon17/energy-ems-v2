<template>
  <PageContainer>
    <template #title>报表中心</template>
    <template #description>自定义报表模板 · 行=站点指标 列=完整自然日 · Excel 导出</template>

    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="siteId" placeholder="站点" style="width: 200px" @change="onSiteChange">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-select v-model="templateId" placeholder="报表模板" style="width: 220px" :disabled="!templates.length" @change="onTemplateChange">
          <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
        <el-date-picker
          v-model="range"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="起始日"
          end-placeholder="结束日（不含）"
          style="width: 260px"
          @change="preview.reload"
        />
        <el-button type="primary" :disabled="!canPreview" :loading="preview.loading.value" @click="preview.reload">
          生成预览
        </el-button>
        <el-button :disabled="!canPreview || !previewData" :loading="exporting" @click="onExport">导出 Excel</el-button>
        <el-button text type="primary" @click="openManager">管理模板</el-button>
      </div>

      <el-alert
        v-if="preview.error.value"
        :title="preview.error.value"
        type="error"
        show-icon
        :closable="false"
        style="margin-top: 12px"
      >
        <el-button size="small" type="primary" plain @click="preview.reload">重试</el-button>
      </el-alert>
      <template v-else>
        <el-table
          v-if="previewData && previewData.columns.length"
          v-loading="preview.loading.value"
          :data="tableRows"
          size="small"
          border
          style="margin-top: 12px"
          max-height="480"
        >
          <el-table-column prop="label" label="指标" width="180" fixed="left" />
          <el-table-column v-for="(col, i) in previewData.columns" :key="col" :label="col" min-width="96">
            <template #default="{ row }">{{ fmtCell(row.values[i]) }}</template>
          </el-table-column>
        </el-table>
        <el-alert
          v-if="previewData"
          :title="previewData.note"
          type="info"
          :closable="false"
          style="margin-top: 12px"
        />
        <el-empty
          v-if="!previewData || !previewData.columns.length"
          :description="canPreview ? '点击上方「生成预览」查看报表；没有合适模板时先「管理模板」新建' : '选择站点、模板与日期范围后生成预览'"
        >
          <el-button text type="primary" @click="openManager">管理模板</el-button>
        </el-empty>
      </template>
    </el-card>

    <!-- 模板管理抽屉：列表 + 行编辑 -->
    <FormDrawer v-model="managerVisible" title="报表模板管理" size="560px">
      <el-table :data="templates" size="small" empty-text="该站点暂无模板">
        <el-table-column prop="name" label="模板名" min-width="120" />
        <el-table-column label="行数" width="70">
          <template #default="{ row }">{{ parseRows(row.rowsJson).length }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openForm(row)">编辑</el-button>
            <el-button size="small" text type="danger" @click="onDelete(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button :disabled="!siteId" type="primary" @click="openForm(null)">新建模板</el-button>
      </template>
    </FormDrawer>

    <FormDrawer v-model="formVisible" :title="form.id ? '编辑模板' : '新建模板'" size="520px" :loading="saving" @submit="onSave">
      <el-form label-width="80px">
        <el-form-item label="模板名" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
      </el-form>
      <div v-for="(row, i) in formRows" :key="i" class="row-editor">
        <el-input v-model="row.ref" placeholder="指标名，如 importKwh" style="width: 180px" />
        <el-input v-model="row.label" placeholder="显示名" style="width: 140px" />
        <el-select v-model="row.agg" style="width: 92px">
          <el-option label="求和" value="SUM" />
          <el-option label="均值" value="AVG" />
        </el-select>
        <el-button text type="danger" @click="formRows.splice(i, 1)">删</el-button>
      </div>
      <el-button size="small" text type="primary" @click="formRows.push({ ref: '', label: '', agg: 'SUM' })">
        + 添加行
      </el-button>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { usePageData } from '@/composables/usePageData'
import { listSites, type Site } from '@/api/site'
import {
  createReportTemplate,
  deleteReportTemplate,
  exportReport,
  listReportTemplates,
  previewReport,
  updateReportTemplate,
  type ReportPreview,
  type ReportRowDef,
  type ReportTemplate
} from '@/api/report'

function defaultRange(): [string, string] {
  // end 语义为「不含」：取明天，含今天。报表按「完整自然日」出值，窗口收窄到 7 天
  // 更贴合近期连续遥测（30 天窗口里大量日期遥测不全，会整列显示 —）
  // 本地日期：toISOString 是 UTC，东八区 0-8 点会整体偏移一天
  const fmt = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const end = new Date(); end.setDate(end.getDate() + 1)
  const start = new Date(); start.setDate(start.getDate() - 6)
  return [fmt(start), fmt(end)]
}

const sites = ref<Site[]>([])
const siteId = ref<number>()
const templateId = ref<number>()
const range = ref<[string, string]>(defaultRange())
const templates = ref<ReportTemplate[]>([])
const managerVisible = ref(false)
const formVisible = ref(false)
const saving = ref(false)
const exporting = ref(false)
const previewData = ref<ReportPreview | null>(null)

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length && !siteId.value) siteId.value = rows[0].id
  })
  .catch(() => {})

watch(siteId, () => {
  // 站点异步加载完成/切换后重载模板与预览
  if (siteId.value) void loadTemplates()
})

async function loadTemplates() {
  if (!siteId.value) {
    templates.value = []
    return
  }
  templates.value = (await listReportTemplates(siteId.value)) ?? []
  if (!templates.value.some((t) => t.id === templateId.value)) {
    templateId.value = templates.value[0]?.id
  }
  previewData.value = null
  // 模板就绪后自动生成一次（打开页面即可看到数据，默认窗口近 30 天）
  if (templateId.value) void preview.reload()
}

function onSiteChange() {
  templateId.value = undefined
  void loadTemplates()
}

function onTemplateChange() {
  previewData.value = null
}

const canPreview = computed(() => !!(siteId.value && templateId.value && range.value?.[0] && range.value?.[1]))

const preview = usePageData<ReportPreview>(() => {
  if (!canPreview.value) {
    return Promise.resolve({ columns: [], rows: [], note: '' })
  }
  return previewReport(templateId.value!, siteId.value!, range.value![0], range.value![1])
})
watch(preview.data, (v) => (previewData.value = v ?? null))
// R116：失败路径不得残留旧预览——错误态展示「重试」时，上次成功的数据留在表格里会误导
watch(preview.error, (e) => {
  if (e) previewData.value = null
})

const tableRows = computed(() =>
  (previewData.value?.rows ?? []).map((r) => ({ label: r.label, values: r.values }))
)

function fmtCell(v: number | null) {
  return v == null ? '—' : String(v)
}

async function onExport() {
  if (!canPreview.value) return
  exporting.value = true
  try {
    const blob = await exportReport(templateId.value!, siteId.value!, range.value![0], range.value![1])
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    const tpl = templates.value.find((t) => t.id === templateId.value)
    a.download = `${tpl?.name ?? 'report'}_${range.value![0]}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}

// ---- 模板管理 ----
function parseRows(json: string): ReportRowDef[] {
  try {
    return JSON.parse(json) as ReportRowDef[]
  } catch {
    return []
  }
}

const form = ref<Partial<ReportTemplate>>({})
const formRows = ref<ReportRowDef[]>([{ ref: '', label: '', agg: 'SUM' }])

function openForm(row: ReportTemplate | null) {
  form.value = row ? { ...row } : { siteId: siteId.value, name: '', granularity: 'day', rowsJson: '[]', enabled: 1 }
  formRows.value = row ? parseRows(row.rowsJson) : [{ ref: '', label: '', agg: 'SUM' }]
  formVisible.value = true
}

async function onSave() {
  if (!form.value.name?.trim() || !formRows.value.length) {
    ElMessage.warning('模板名与至少一行指标必填')
    return
  }
  if (formRows.value.some((r) => !r.ref.trim() || !r.label.trim())) {
    ElMessage.warning('行指标名与显示名不能为空')
    return
  }
  saving.value = true
  try {
    const payload = { ...form.value, rowsJson: JSON.stringify(formRows.value) } as ReportTemplate
    if (form.value.id) {
      await updateReportTemplate(form.value.id, payload)
      ElMessage.success('已保存')
    } else {
      await createReportTemplate(payload)
      ElMessage.success('已创建')
    }
    formVisible.value = false
    await loadTemplates()
  } finally {
    saving.value = false
  }
}

async function onDelete(row: ReportTemplate) {
  await ElMessageBox.confirm(`删除模板「${row.name}」？`, '确认', { type: 'warning' })
  await deleteReportTemplate(row.id!)
  ElMessage.success('已删除')
  await loadTemplates()
}

function openManager() {
  managerVisible.value = true
}
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.row-editor {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}
</style>
