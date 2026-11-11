<template>
  <div class="tab-card">
    <div class="tab-tip">
      日/月账单生成走幂等计费引擎：HTTP 成功只代表任务受理，须看返回的 status（success/failed）。
      费率变更后重算应在弹窗里递增账单版本号。
    </div>
    <el-row :gutter="16">
      <el-col :span="12">
        <div class="gen-card">
          <div class="gen-title">生成日账单</div>
          <el-form label-width="90px" size="small">
            <el-form-item label="站点">
              <el-select v-model="dailyForm.siteId" placeholder="选择站点" style="width: 100%">
                <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="日期">
              <el-date-picker v-model="dailyForm.date" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
            <el-form-item label="账单版本">
              <el-input-number v-model="dailyForm.billVersion" :min="1" :max="99" controls-position="right" style="width: 140px" />
              <span class="ver-tip">费率变更重算时 +1</span>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="generating === 'daily'" @click="onGenerate('daily')">生成</el-button>
            </el-form-item>
          </el-form>
        </div>
      </el-col>
      <el-col :span="12">
        <div class="gen-card">
          <div class="gen-title">生成月账单</div>
          <el-form label-width="90px" size="small">
            <el-form-item label="站点">
              <el-select v-model="monthlyForm.siteId" placeholder="选择站点" style="width: 100%">
                <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="账期">
              <el-date-picker v-model="monthlyForm.yyyyMM" type="month" value-format="YYYY-MM" style="width: 100%" />
            </el-form-item>
            <el-form-item label="账单版本">
              <el-input-number v-model="monthlyForm.billVersion" :min="1" :max="99" controls-position="right" style="width: 140px" />
              <span class="ver-tip">费率变更重算时 +1</span>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="generating === 'monthly'" @click="onGenerate('monthly')">生成</el-button>
            </el-form-item>
          </el-form>
        </div>
      </el-col>
    </el-row>

    <!-- 任务受理结果：受理 ≠ 成功，status/错误如实展示 -->
    <el-alert
      v-if="lastJob"
      :type="lastJob.status === 'success' ? 'success' : lastJob.status === 'failed' ? 'error' : 'info'"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      :title="`任务 ${lastJob.jobId}（${lastJob.jobType}）状态：${lastJob.status}`"
      :description="lastJob.errorMsg || lastJob.resultSnippet || ''"
    />

    <ProTable ref="dailyTableRef" :loader="loadDaily">
      <template #search>
        <el-select
          v-model="dailyQuery.siteId"
          placeholder="全部站点"
          clearable
          style="width: 170px"
          @change="refreshDaily"
        >
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始"
          end-placeholder="结束"
          style="margin-left: 8px; width: 260px"
          @change="refreshDaily"
        />
      </template>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点" min-width="140">
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column prop="billDate" label="账单日" width="120" />
      <el-table-column label="电量(kWh)" width="110" align="right">
        <template #default="{ row }">{{ fmtNum(row.kwh) }}</template>
      </el-table-column>
      <el-table-column label="电费(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.energyFee) }}</template>
      </el-table-column>
      <el-table-column label="需量费(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.demandFee) }}</template>
      </el-table-column>
      <el-table-column label="合计(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.totalFee) }}</template>
      </el-table-column>
      <el-table-column label="冲正" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.reversedOf" type="warning" size="small" disable-transitions>
            冲正 #{{ row.reversedOf }}
          </el-tag>
          <span v-else>--</span>
        </template>
      </el-table-column>
    </ProTable>
    <!-- 已生成月账单（只读）：接通 listMonthlyBills，展示幂等计费引擎产物 -->
    <div class="gen-card" style="padding-bottom: 14px">
      <div class="gen-title">已生成月账单</div>
      <div style="margin-bottom: 12px">
        <span style="font-size:12px;color:var(--text-secondary);margin-right:6px">站点</span>
        <el-select v-model="monthlyQuery.siteId" placeholder="全部站点" clearable size="small" style="width: 170px" @change="loadMonthly">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <span style="font-size:12px;color:var(--text-secondary);margin:0 6px 0 12px">年份</span>
        <el-select v-model="monthlyQuery.year" size="small" style="width: 120px" @change="loadMonthly">
          <el-option v-for="y in yearOptions" :key="y" :label="`${y} 年`" :value="y" />
        </el-select>
        <el-button size="small" :loading="monthlyLoading" style="margin-left: 8px" @click="loadMonthly">刷新</el-button>
      </div>
      <el-table v-loading="monthlyLoading" :data="monthlyRows" size="small" border>
        <el-table-column prop="billMonth" label="账期" width="110" />
        <el-table-column label="站点" min-width="140">
          <template #default="{ row }">{{ siteName(row.siteId) }}</template>
        </el-table-column>
        <el-table-column label="电量(kWh)" width="110" align="right">
          <template #default="{ row }">{{ fmtNum(row.kwh) }}</template>
        </el-table-column>
        <el-table-column label="电费(元)" width="110" align="right">
          <template #default="{ row }">{{ fmtMoney(row.energyFee) }}</template>
        </el-table-column>
        <el-table-column label="需量费(元)" width="110" align="right">
          <template #default="{ row }">{{ fmtMoney(row.demandFee) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="110" align="right">
          <template #default="{ row }">{{ fmtMoney(row.totalFee) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">{{ row.status || '--' }}</template>
        </el-table-column>
        <template #empty><el-empty :image-size="60" description="该筛选条件下暂无已生成月账单" /></template>
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import ProTable from '@/components/ProTable.vue'
import { fmtMoney, fmtNum } from '@/utils/format'
import { listMonthlyBills, pageDailyBills, generateDailyBill, generateMonthlyBill, type BillingJob, type BillDaily, type BillMonthly } from '@/api/billingAdmin'
import { useSiteOptions } from './useSiteOptions'

const { sites, siteName } = useSiteOptions()

const dailyTableRef = ref<InstanceType<typeof ProTable>>()
const dailyQuery = reactive<{ siteId?: number }>({})
/** 日期区间（daterange 数组），空 = 不过滤 */
const dateRange = ref<[string, string] | null>(null)

async function loadDaily(params: { page: number; size: number }) {
  return pageDailyBills({
    siteId: dailyQuery.siteId,
    start: dateRange.value?.[0],
    end: dateRange.value?.[1],
    page: params.page,
    size: params.size
  }) as Promise<{ records?: BillDaily[]; total?: number }>
}

function refreshDaily() {
  dailyTableRef.value?.refresh()
}

// ---- 生成（管理员动作：仅 SUPER_ADMIN/admin 可见本 Tab，由父级控制）----
const dailyForm = reactive<{ siteId?: number; date?: string; billVersion: number }>({ billVersion: 1 })
const monthlyForm = reactive<{ siteId?: number; yyyyMM?: string; billVersion: number }>({ billVersion: 1 })
const generating = ref<'daily' | 'monthly' | ''>('')
const lastJob = ref<BillingJob | null>(null)

async function onGenerate(kind: 'daily' | 'monthly') {
  if (kind === 'daily') {
    if (!dailyForm.siteId || !dailyForm.date) {
      ElMessage.warning('请选择站点与日期')
      return
    }
    generating.value = 'daily'
    try {
      lastJob.value = await generateDailyBill({ siteId: dailyForm.siteId, date: dailyForm.date, billVersion: dailyForm.billVersion })
      dailyForm.billVersion = 1
    } finally {
      generating.value = ''
    }
  } else {
    if (!monthlyForm.siteId || !monthlyForm.yyyyMM) {
      ElMessage.warning('请选择站点与账期')
      return
    }
    generating.value = 'monthly'
    try {
      lastJob.value = await generateMonthlyBill({ siteId: monthlyForm.siteId, yyyyMM: monthlyForm.yyyyMM, billVersion: monthlyForm.billVersion })
      monthlyForm.billVersion = 1
    } finally {
      generating.value = ''
    }
  }
  ElMessage.success('任务已受理，结果见下方状态条')
  refreshDaily()
  void loadMonthly()
}

// ---- 已生成月账单（只读）：接通 listMonthlyBills 死接口，展示幂等计费引擎产物 ----
const yearOptions = Array.from({ length: 6 }, (_, i) => new Date().getFullYear() - i)
const monthlyQuery = reactive<{ siteId?: number; year: number }>({ year: new Date().getFullYear() })
const monthlyRows = ref<BillMonthly[]>([])
const monthlyLoading = ref(false)

async function loadMonthly() {
  monthlyLoading.value = true
  try {
    monthlyRows.value = (await listMonthlyBills({ siteId: monthlyQuery.siteId, year: monthlyQuery.year })) ?? []
  } catch {
    monthlyRows.value = []
  } finally {
    monthlyLoading.value = false
  }
}
void loadMonthly()
</script>

<style scoped>
.tab-card {
  padding-top: 4px;
}
.tab-tip {
  font-size: 12px;
  color: var(--text-secondary);
  margin-bottom: 12px;
}
.gen-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  padding: 14px 16px 2px;
  margin-bottom: 16px;
}
.gen-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 8px;
}
.ver-tip {
  margin-left: 8px;
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
