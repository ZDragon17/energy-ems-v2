<template>
  <PageContainer>
    <template #title>能碳报表</template>
    <template #description>Scope 2 外购电力碳排 · 光伏自发自用零碳 · 因子可维护</template>

    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="siteId" placeholder="站点" style="width: 200px">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-date-picker
          v-model="range"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="起始日"
          end-placeholder="结束日（不含）"
          style="width: 260px"
          @change="carbon.reload"
        />
        <el-button type="primary" :disabled="!canLoad" :loading="carbon.loading.value" @click="carbon.reload">
          生成
        </el-button>
        <el-button :disabled="!canLoad" :loading="exporting" @click="onExportBills">导出日账单</el-button>
        <el-button text type="primary" @click="openFactors">排放因子</el-button>
      </div>

      <template v-if="carbon.data.value">
        <el-row :gutter="16" style="margin-top: 12px">
          <el-col :span="8">
            <div class="stat"><div class="stat-num">{{ fmtNum(carbon.data.value.totalEmissionTon) }}</div><div class="stat-label">总排放（tCO₂）</div></div>
          </el-col>
          <el-col :span="8">
            <div class="stat"><div class="stat-num">{{ carbon.data.value.totalPurchaseKwh.toLocaleString() }}</div><div class="stat-label">外购电力（kWh）</div></div>
          </el-col>
          <el-col :span="8">
            <div class="stat"><div class="stat-num">{{ carbon.data.value.totalPvKwh.toLocaleString() }}</div><div class="stat-label">光伏零碳电量（kWh）</div></div>
          </el-col>
        </el-row>
        <p class="note">因子 {{ carbon.data.value.factor }} kgCO₂/kWh · {{ carbon.data.value.factorSource }} · {{ carbon.data.value.note }}</p>

        <ChartCard
          title="日碳排趋势"
          subtitle="kgCO₂"
          :loading="carbon.loading.value"
          :error="carbon.error.value"
          :empty="empty"
          :option="emissionOption"
          height="340px"
          style="margin-top: 8px"
          @retry="carbon.reload"
        >
          <!-- 全零区分「无账单数据」与「账单电量为0」：前者引导去生成账单，后者说明无外购（全光伏覆盖） -->
          <template #empty>
            <el-empty :image-size="72"
              :description="carbon.data.value?.hasBillData === false
                ? '所选时间范围内暂无电费账单数据，先生成日账单后即可核算碳排'
                : '时间范围内账单电量为 0（全部由光伏自发自用覆盖），无外购电力碳排'" />
          </template>
        </ChartCard>
      </template>
      <el-empty v-else-if="!carbon.loading.value" description="选择站点与日期范围后生成" />
    </el-card>

    <!-- 因子维护（admin，后端模块规则拦截写） -->
    <el-dialog v-model="factorVisible" title="排放因子" width="720px" append-to-body>
      <el-table :data="factors" size="small">
        <el-table-column prop="region" label="区域" width="90" />
        <el-table-column prop="year" label="年份" width="80" />
        <el-table-column prop="factor" label="kgCO₂/kWh" width="120" />
        <el-table-column prop="source" label="来源" min-width="220" show-overflow-tooltip />
        <el-table-column label="启用" width="70">
          <template #default="{ row }">{{ row.enabled === 1 ? '是' : '否' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openFactorForm(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="factorVisible = false">关闭</el-button>
        <el-button type="primary" @click="openFactorForm(null)">新增因子</el-button>
      </template>
    </el-dialog>

    <FormDrawer v-model="factorFormVisible" :title="factorForm.id ? '编辑因子' : '新增因子'" size="420px" :loading="saving" @submit="onSaveFactor">
      <el-form label-width="90px">
        <el-form-item label="区域">
          <el-input v-model="factorForm.region" placeholder="全国" :disabled="!!factorForm.id" />
        </el-form-item>
        <el-form-item label="年份" required>
          <el-input-number v-model="factorForm.year" :min="2000" :max="2100" :disabled="!!factorForm.id" />
        </el-form-item>
        <el-form-item label="因子" required>
          <el-input-number v-model="factorForm.factor" :step="0.0001" :precision="6" :min="0.0001" :max="9.9999" />
          <span class="unit">kgCO₂/kWh</span>
        </el-form-item>
        <el-form-item label="来源">
          <el-input v-model="factorForm.source" placeholder="公告名/文号" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="factorForm.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
// 复审 F-11：导出 API end 含端点而页面区间「结束日不含」，导出前减一天对齐
function dayOffset(date: string, days: number): string {
  const d = new Date(date)
  d.setDate(d.getDate() + days)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ChartCard from '@/components/ChartCard.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import { usePageData } from '@/composables/usePageData'
import { lineChartBase } from '@/utils/chartTheme'
import { fmtNum } from '@/utils/format'
import { listSites, type Site } from '@/api/site'
import { exportDailyBills } from '@/api/billingAdmin'
import {
  getCarbonMonthly,
  listFactors,
  createFactor,
  updateFactor,
  type EmissionFactor
} from '@/api/carbon'

function defaultRange(): [string, string] {
  // end 语义为「不含」：取明天，含今天（账单/遥测数据到昨天，窗口覆盖最近 30 天）
  // 本地日期：toISOString 是 UTC，东八区 0-8 点会整体偏移一天
  const fmt = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const end = new Date(); end.setDate(end.getDate() + 1)
  const start = new Date(); start.setDate(start.getDate() - 29)
  return [fmt(start), fmt(end)]
}

const sites = ref<Site[]>([])
const siteId = ref<number>()
const range = ref<[string, string]>(defaultRange())
const factorVisible = ref(false)
const factorFormVisible = ref(false)
const saving = ref(false)

const exporting = ref(false)
/** 导出日账单：与页面同站点/同区间（blob 下载），文件名按区间命名 */
async function onExportBills() {
  if (!siteId.value || !range.value?.[0] || !range.value?.[1]) return
  exporting.value = true
  try {
    const blob = (await exportDailyBills({
      siteId: siteId.value,
      start: range.value[0],
      // 页面区间 end 不含（取明天做开区间），导出 API end 含端点 → 减一天对齐
      end: dayOffset(range.value[1], -1),
    })) as unknown as Blob
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `日账单-${range.value[0]}_${range.value[1]}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } finally {
    exporting.value = false
  }
}
const factors = ref<EmissionFactor[]>([])

listSites({ pageNum: 1, pageSize: 100 })
  .then((res: unknown) => {
    const rows = (Array.isArray(res) ? res : (res as { records?: Site[] }).records) ?? []
    sites.value = rows
    if (rows.length && !siteId.value) siteId.value = rows[0].id
  })
  .catch(() => {})

const canLoad = computed(() => !!(siteId.value && range.value?.[0] && range.value?.[1]))

const carbon = usePageData(() => {
  if (!canLoad.value) return Promise.resolve(null)
  return getCarbonMonthly(siteId.value!, range.value![0], range.value![1])
})

watch(siteId, () => {
  // 站点异步加载完成/切换后重查（usePageData 首次执行时 siteId 尚未就绪）
  if (siteId.value) void carbon.reload()
  if (factorVisible.value) loadFactors()
})

/** 打开因子弹窗：每次打开都刷新列表（R32 实测：直接 v-model 置 true 不加载，弹窗恒空） */
function openFactors() {
  factorVisible.value = true
  loadFactors()
}

const empty = computed(() => !(carbon.data.value?.days ?? []).some((d) => d.emissionKg > 0))

const emissionOption = computed(() => {
  const days = carbon.data.value?.days ?? []
  return lineChartBase(
    days.map((d) => d.date.slice(5)),
    [
      {
        name: '日碳排',
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 4,
        data: days.map((d) => d.emissionKg),
        areaStyle: { opacity: 0.15 }
      }
    ]
  )
})

function loadFactors() {
  listFactors().then((r) => (factors.value = r ?? [])).catch(() => (factors.value = []))
}

const factorForm = ref<Partial<EmissionFactor>>({})

function openFactorForm(row: EmissionFactor | null) {
  factorForm.value = row
    ? { ...row }
    : { region: '全国', year: new Date().getFullYear() - 1, media: 'electricity', factor: 0.5366, enabled: 1 }
  factorFormVisible.value = true
  if (!factors.value.length) loadFactors()
}

async function onSaveFactor() {
  saving.value = true
  try {
    if (factorForm.value.id) {
      await updateFactor(factorForm.value.id, factorForm.value as EmissionFactor)
      ElMessage.success('已保存')
    } else {
      await createFactor(factorForm.value as EmissionFactor)
      ElMessage.success('已新增')
    }
    factorFormVisible.value = false
    loadFactors()
    carbon.reload()
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.stat {
  background: var(--bg-page, #f5f7fa);
  border-radius: 8px;
  padding: 16px;
  text-align: center;
}
.stat-num {
  font-size: 26px;
  font-weight: 700;
}
.stat-label {
  color: var(--text-secondary, #909399);
  font-size: 13px;
  margin-top: 4px;
}
.note {
  color: var(--text-secondary, #909399);
  font-size: 12px;
  margin: 10px 0 0;
}
.unit {
  margin-left: 8px;
  color: var(--text-secondary, #909399);
  font-size: 12px;
}
</style>
