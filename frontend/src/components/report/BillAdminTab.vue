<template>
  <div class="tab-card">
    <el-row v-if="userStore.isAdmin" :gutter="16">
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
        <el-table-column label="结算电表" min-width="145" show-overflow-tooltip>
          <template #default="{ row }">{{ meterScopeText(row.meterScope) }}</template>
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
          <template #default="{ row }">
            <el-tag :type="STATUS_TAG[row.status] || 'info'" size="small" disable-transitions>
              {{ STATUS_TEXT[row.status] || row.status || '--' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="封账" width="95">
          <template #default="{ row }">
            <el-tag v-if="row.billingPeriodId" type="success" size="small">已封账</el-tag>
            <span v-else>未封账</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="205" fixed="right">
          <template #default="{ row }">
            <el-button v-if="userStore.isAdmin && row.status === 'generated'" size="small" link type="primary" :loading="confirmingId === row.id" @click="onConfirm(row)">确认账单</el-button>
            <!-- 复审 CT-03：后端要求「只封已结束自然月」，前端预判禁用避免跨月首日必撞 409 -->
            <el-button
              v-if="userStore.isAdmin && !row.billingPeriodId && (row.status === 'confirmed' || row.status === 'paid')"
              size="small" link type="primary" :disabled="!monthEnded(row.billMonth)" :loading="closingId === row.id"
              :title="monthEnded(row.billMonth) ? '' : '只能封账已结束的自然月'" @click="onClose(row)"
            >封账</el-button>
            <el-button size="small" link type="primary" @click="openPayments(row)">收款记录</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-button v-if="monthlyLoadFailed" link type="primary" @click="loadMonthly">月账单加载失败，重试</el-button>
          <el-empty v-else-if="!monthlyLoading" :image-size="60" description="该站点和年份暂无月账单" />
        </template>
      </el-table>
    </div>

    <!-- 收款管理抽屉：金额、方式、流水号、发票、幂等键与撤销语义全部与后端对齐 -->
    <el-drawer v-model="payDrawer" :title="`收款管理 · ${payBill?.billMonth ?? ''} · ${payBill ? siteName(payBill.siteId) : ''}（合计 ¥${payBill ? fmtMoney(payBill.totalFee) : '--'}）`" size="620px" append-to-body>
      <div v-if="payBill" class="pay-summary">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="账单状态">{{ STATUS_TEXT[payBill.status || ''] || payBill.status }}</el-descriptions-item>
          <el-descriptions-item label="应收合计">¥ {{ fmtMoney(payBill.totalFee) }}</el-descriptions-item>
          <el-descriptions-item label="已登记有效收款">{{ payLoading || payLoadFailed ? '—' : `¥ ${fmtMoney(paidTotal)}` }}</el-descriptions-item>
          <el-descriptions-item label="超出应收">{{ payLoading || payLoadFailed ? '—' : `¥ ${fmtMoney(overpay)}` }}</el-descriptions-item>
        </el-descriptions>
        <p class="pay-tip">合计（含多笔）≥ 应收时账单自动置 paid；超出部分单独显示，不退回、不拆分。误录登记可由本人在当日、未开发票时撤销。</p>
      </div>

      <el-divider content-position="left">收款记录</el-divider>
      <el-table :data="payments" v-loading="payLoading" size="small" border>
        <el-table-column prop="id" label="ID" width="64" />
        <el-table-column label="金额(元)" width="100" align="right">
          <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
        </el-table-column>
        <el-table-column label="收款时间" min-width="170">
          <template #default="{ row }">{{ row.paidAt }}</template>
        </el-table-column>
        <el-table-column label="方式" width="80">
          <template #default="{ row }">{{ PAY_METHOD_TEXT[row.method] || row.method }}</template>
        </el-table-column>
        <el-table-column prop="reference" label="流水号" min-width="110" show-overflow-tooltip />
        <el-table-column label="发票" width="110">
          <template #default="{ row }">{{ row.invoiceNo || '--' }}</template>
        </el-table-column>
        <el-table-column label="备注" min-width="100" show-overflow-tooltip>
          <template #default="{ row }">{{ row.note || '--' }}</template>
        </el-table-column>
        <el-table-column v-if="userStore.isAdmin" label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button v-if="canDeletePayment(row)" size="small" link type="danger" :loading="deletingId === row.id"
              :disabled="deletingId !== null || payLoading || paySaving || isPendingReceipt(row)"
              @click="onDeletePayment(row)">撤销（仅限当日）</el-button>
            <span v-else>--</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-button v-if="payLoadFailed && payBill" link type="primary" @click="loadPayments(payBill.id)">收款记录读取失败，重试</el-button>
          <el-empty v-else-if="!payLoading" :image-size="50" description="暂无有效收款登记" />
        </template>
      </el-table>

      <template v-if="userStore.isAdmin">
      <el-divider content-position="left">登记一笔收款</el-divider>
      <el-alert v-if="pendingPayment && !paySaving" type="warning" :closable="false" show-icon
        title="上次登记结果待确认，可重试原请求。刷新或离开报表前，请先核对该笔收款。" />
      <el-form :model="payForm" label-width="100px" size="small" :disabled="paySaving || !!pendingPayment">
        <el-form-item label="金额(元)" required>
          <el-input-number v-model="payForm.amount" :min="0.01" :max="9999999999.99" :precision="2" controls-position="right" style="width: 190px" />
        </el-form-item>
        <el-form-item label="收款时间" required>
          <el-date-picker v-model="payForm.paidAt" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="默认当前时间" style="width: 260px" />
          <span class="tz-tip">按本机时区解释，提交带时区时间戳</span>
        </el-form-item>
        <el-form-item label="收款方式" required>
          <el-select v-model="payForm.method" style="width: 190px">
            <el-option v-for="m in PAY_METHODS" :key="m.value" :label="m.label" :value="m.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="外部流水号">
          <el-input v-model="payForm.reference" maxlength="64" placeholder="同一账单内唯一，可空" />
        </el-form-item>
        <el-form-item label="发票号">
          <el-input v-model="payForm.invoiceNo" maxlength="64" placeholder="可空；填写后不可自助撤销" />
        </el-form-item>
        <el-form-item label="发票时间">
          <el-date-picker v-model="payForm.invoiceAt" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss" placeholder="可空" style="width: 260px" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="payForm.note" maxlength="255" placeholder="可空" />
        </el-form-item>
      </el-form>
      <el-button type="primary" :loading="paySaving" :disabled="!canRegisterPayment" @click="onRegisterPayment">
        {{ pendingPayment && !paySaving ? '重试登记' : '登记收款' }}
      </el-button>
      </template>
      <span v-if="!pendingPayment" class="tz-tip">已确认且未结清的账单可登记收款。</span>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import ProTable from '@/components/ProTable.vue'
import { fmtMoney, fmtNum } from '@/utils/format'
import { ApiResponseError } from '@/api/request'
import {
  listMonthlyBills, pageDailyBills, generateDailyBill, generateMonthlyBill,
  confirmMonthlyBill, closeMonthlyBill, listPayments, registerPayment, deletePayment,
  type BillingJob, type BillDaily, type BillMonthly, type BillPayment, type BillPaymentSave
} from '@/api/billingAdmin'
import { useSiteOptions } from './useSiteOptions'
import { useUserStore } from '@/stores/user'

/** 状态标签：generated=待确认 / confirmed=待收款 / paid=已结清 */
const STATUS_TEXT: Record<string, string> = { generated: '待确认', confirmed: '待收款', paid: '已结清' }
const STATUS_TAG: Record<string, string> = { generated: 'warning', confirmed: 'primary', paid: 'success' }
const PAY_METHODS = [
  { value: 'bank', label: '银行转账' }, { value: 'alipay', label: '支付宝' },
  { value: 'wechat', label: '微信' }, { value: 'offline', label: '线下收款' }, { value: 'other', label: '其他' }
]
const PAY_METHOD_TEXT: Record<string, string> = Object.fromEntries(PAY_METHODS.map((m) => [m.value, m.label]))

const { sites, siteName } = useSiteOptions()
const userStore = useUserStore()
const props = defineProps<{ siteId?: number }>()

const dailyTableRef = ref<InstanceType<typeof ProTable>>()
const dailyQuery = reactive<{ siteId?: number }>({ siteId: props.siteId })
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
    } catch {
      // F-8 双弹清理：拦截器已统一弹错；return 保留（失败不弹成功提示、不刷新）
      return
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
    } catch {
      // F-8 双弹清理：拦截器已统一弹错；return 保留（失败不弹成功提示、不刷新）
      return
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
const monthlyQuery = reactive<{ siteId?: number; year: number }>({ siteId: props.siteId, year: new Date().getFullYear() })
const monthlyRows = ref<BillMonthly[]>([])
const monthlyLoading = ref(false)
const monthlyLoadFailed = ref(false)
let latestMonthlyLoad = 0

async function loadMonthly() {
  const load = ++latestMonthlyLoad
  monthlyLoading.value = true
  monthlyLoadFailed.value = false
  try {
    const rows = await listMonthlyBills({ siteId: monthlyQuery.siteId, year: monthlyQuery.year })
    if (load === latestMonthlyLoad) monthlyRows.value = rows ?? []
  } catch {
    if (load === latestMonthlyLoad) {
      monthlyRows.value = []
      monthlyLoadFailed.value = true
    }
  } finally {
    if (load === latestMonthlyLoad) monthlyLoading.value = false
  }
}
void loadMonthly()
watch(() => props.siteId, (id) => {
  dailyQuery.siteId = id
  monthlyQuery.siteId = id
  refreshDaily()
  void loadMonthly()
})

// ---- 账单确认（generated → confirmed，CAS 幂等）----
const confirmingId = ref<number | null>(null)
async function onConfirm(row: BillMonthly) {
  confirmingId.value = row.id
  try {
    const updated = await confirmMonthlyBill(row.id)
    row.status = updated?.status ?? 'confirmed'
    ElMessage.success('账单已确认，可登记收款')
  } catch {
    // 409（已确认/已结清）等业务拒绝与网络失败的提示由拦截器统一弹出（F-8 双弹清理），
    // 此处仅收敛 confirming 态、不产生未处理的 Promise 拒绝
  } finally {
    confirmingId.value = null
  }
}

/** 复审 CT-03：billMonth(yyyy-MM) 是否已结束（早于当前自然月），与后端封账门一致 */
function monthEnded(billMonth: string): boolean {
  const [y, m] = billMonth.split('-').map(Number)
  if (!y || !m) return false
  const now = new Date()
  return y * 12 + m < now.getFullYear() * 12 + (now.getMonth() + 1)
}

function meterScopeText(scope?: string | null) {
  if (!scope) return '历史范围未记录'
  try {
    const meters = JSON.parse(scope)
    return Array.isArray(meters) && meters.length ? meters.join('、') : '历史范围未记录'
  } catch {
    return '计量范围无法读取'
  }
}

const closingId = ref<number | null>(null)
async function onClose(row: BillMonthly) {
  if (closingId.value !== null) return
  closingId.value = row.id
  try {
    const confirmed = await ElMessageBox.confirm(
      `${siteName(row.siteId)} · ${row.billMonth}。结算电表为 ${meterScopeText(row.meterScope)}。封账后该月计费明细将锁定。`,
      '确认封账',
      { type: 'warning' }
    ).catch(() => false)
    if (!confirmed) return
    const updated = await closeMonthlyBill(row.id).catch((e: unknown) => {
      // 复审 CT-02：封账 409（未结束月/金额漂移/口径不一致/Phase 1 计量丢弃）
      // 与 422（meter_scope）在全局 toast 2s 节流窗口内可能被吞，
      // 本地兜底显式提示后端原文（含"存在 N 帧遥测丢弃"时引导先补齐计量，与 onConfirm 同模式）
      const msg = e instanceof Error ? e.message : '封账失败，请稍后重试'
      ElMessage.error(msg)
      return null
    })
    if (!updated) return
    row.billingPeriodId = updated.billingPeriodId
    ElMessage.success('账期已封账')
  } finally {
    closingId.value = null
  }
}

// ---- 收款抽屉 ----
const payDrawer = ref(false)
const payBill = ref<BillMonthly | null>(null)
const payments = ref<BillPayment[]>([])
const payLoading = ref(false)
const payLoadFailed = ref(false)
const paySaving = ref(false)
const deletingId = ref<number | null>(null)
let latestPaymentLoad = 0

type PaymentForm = {
  amount: number | null
  paidAt: string
  method: BillPaymentSave['method']
  reference: string
  invoiceNo: string
  invoiceAt: string
  note: string
}
const payForm = reactive<PaymentForm>({ amount: null, paidAt: '', method: 'bank', reference: '', invoiceNo: '', invoiceAt: '', note: '' })
// 收款内容保留在当前报表内存中。重开抽屉时恢复本账单结果待确认的请求。
const pendingByBill = reactive(new Map<number, { form: PaymentForm; payload: BillPaymentSave }>())
const pendingPayment = computed(() => payBill.value && pendingByBill.get(payBill.value.id))
const canRegisterPayment = computed(() => !paySaving.value && deletingId.value === null && (
  !!pendingPayment.value || (payBill.value?.status === 'confirmed' && !payLoading.value && !payLoadFailed.value)
))

function isViewingBill(billId: number) {
  return payDrawer.value && payBill.value?.id === billId
}

/** 本机时区 ISO 偏移（如 +08:00），提交给后端 OffsetDateTime */
function localOffset(date = new Date()): string {
  const m = -date.getTimezoneOffset()
  const sign = m >= 0 ? '+' : '-'
  return `${sign}${String(Math.floor(Math.abs(m) / 60)).padStart(2, '0')}:${String(Math.abs(m) % 60).padStart(2, '0')}`
}

/** 当前本地时间，格式与日期选择器 value-format 一致（YYYY-MM-DDTHH:mm:ss） */
function localNow(): string {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/** 按 "YYYY-MM-DDTHH:mm:ss" 本地时间解析（避免浏览器把空格串当 UTC） */
function parseLocalDateTime(s: string): Date {
  const [datePart, timePart = ''] = s.split('T')
  const [y, mo, d] = datePart.split('-').map(Number)
  const [h, mi, sec] = timePart.split(':').map(Number)
  return new Date(y, (mo || 1) - 1, d || 1, h || 0, mi || 0, sec || 0)
}

function padLocalDateTime(s: string): string {
  // value-format 给出 YYYY-MM-DDTHH:mm:ss，按本地时间解析后补时区即合法 OffsetDateTime
  return s ? `${s}${localOffset(parseLocalDateTime(s))}` : ''
}

/** UUID v4：randomUUID 仅在安全上下文（HTTPS/localhost）可用，普通 HTTP 内网不可用；
 *  回退到 crypto.getRandomValues() 手工拼 v4 格式（requestKey 后端仅按字符串比较） */
function genRequestKey(): string {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40 // version 4
  bytes[8] = (bytes[8] & 0x3f) | 0x80 // RFC 4122 variant
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

function resetPayForm() {
  Object.assign(payForm, {
    amount: null, paidAt: localNow(), method: 'bank',
    reference: '', invoiceNo: '', invoiceAt: '', note: ''
  })
}

function openPayments(row: BillMonthly) {
  payBill.value = row
  payments.value = []
  const pending = pendingByBill.get(row.id)
  if (pending) Object.assign(payForm, pending.form)
  else resetPayForm()
  payDrawer.value = true
  void loadPayments(row.id)
}

async function loadPayments(billId: number) {
  if (!isViewingBill(billId)) return
  const load = ++latestPaymentLoad
  const isCurrent = () => load === latestPaymentLoad && isViewingBill(billId)
  payLoading.value = true
  payLoadFailed.value = false
  try {
    const rows = await listPayments(billId)
    if (isCurrent()) payments.value = rows ?? []
  } catch {
    if (isCurrent()) {
      payments.value = []
      payLoadFailed.value = true
    }
  } finally {
    if (isCurrent()) payLoading.value = false
  }
}

async function refreshPaymentView(billId: number) {
  await Promise.all([loadPayments(billId), loadMonthly()])
  if (!isViewingBill(billId)) return
  const fresh = monthlyRows.value.find((bill) => bill.id === billId)
  if (fresh) payBill.value = fresh
}

const paidTotal = computed(() => payments.value.reduce((sum, p) => sum + Number(p.amount || 0), 0))
const overpay = computed(() => Math.max(0, paidTotal.value - Number(payBill.value?.totalFee || 0)))

/** 服务端是最终权威：这里只隐藏明确不可删的行（本人/无发票）。「当日」用浏览器本地日历日判断会误伤跨时区
 * 场景（服务器 UTC + 用户 +08:00 时本地凌晨登记的收款被误判为昨天），故不做本地日历日预判，
 * 越窗操作交给后端行锁内的当日校验（409 带明确文案）。 */
function canDeletePayment(p: BillPayment): boolean {
  const me = userStore.userInfo?.id
  return !!me && p.createBy === me && !p.invoiceNo
}

function buildPaymentPayload(): BillPaymentSave | undefined {
  if (!payForm.amount || payForm.amount <= 0) {
    ElMessage.warning('请输入收款金额')
    return
  }
  if (!payForm.paidAt) {
    ElMessage.warning('请选择收款时间')
    return
  }
  const payload: BillPaymentSave = {
    amount: payForm.amount,
    paidAt: padLocalDateTime(payForm.paidAt),
    method: payForm.method,
    requestKey: genRequestKey()
  }
  if (payForm.reference.trim()) payload.reference = payForm.reference.trim()
  if (payForm.invoiceNo.trim()) {
    payload.invoiceNo = payForm.invoiceNo.trim()
    if (payForm.invoiceAt) payload.invoiceAt = padLocalDateTime(payForm.invoiceAt)
  }
  if (payForm.note.trim()) payload.note = payForm.note.trim()
  return payload
}

async function onRegisterPayment() {
  const billId = payBill.value?.id
  if (billId == null || !isViewingBill(billId) || !canRegisterPayment.value) return
  const pending = pendingByBill.get(billId)
  const payload = pending?.payload ?? buildPaymentPayload()
  if (!payload) return
  if (!pending) pendingByBill.set(billId, { form: { ...payForm }, payload })
  paySaving.value = true
  try {
    const receipt = await registerPayment(billId, payload)
    if (!receipt?.id || receipt.billMonthlyId !== billId || receipt.requestKey !== payload.requestKey) {
      throw new Error('未收到可核验的收款回执')
    }
    pendingByBill.delete(billId)
    if (isViewingBill(billId)) resetPayForm()
    ElMessage.success('收款已登记')
    await refreshPaymentView(billId)
  } catch (e) {
    // 明确的校验或状态拒绝可修正后重填。网络和服务器故障保留原请求及时间戳供重试。
    if (e instanceof ApiResponseError && (e.code === 400 || e.code === 409)) {
      pendingByBill.delete(billId)
      await refreshPaymentView(billId)
    } else {
      ElMessage.warning('收款结果待确认。请在对应账单中重试原登记。')
    }
  } finally {
    paySaving.value = false
  }
}

function isPendingReceipt(p: BillPayment) {
  return !!p.requestKey && p.requestKey === pendingPayment.value?.payload.requestKey
}

async function onDeletePayment(p: BillPayment) {
  const billId = p.billMonthlyId
  if (!isViewingBill(billId) || payLoading.value || paySaving.value || deletingId.value !== null || isPendingReceipt(p)) return
  deletingId.value = p.id
  try {
    try {
      await ElMessageBox.confirm(`撤销收款 #${p.id}（¥${fmtMoney(p.amount)}）？保留登记痕迹并从合计中剔除。`, '撤销确认', { type: 'warning' })
    } catch {
      return
    }
    if (!isViewingBill(billId)) return
    await deletePayment(billId, p.id)
    ElMessage.success('已撤销')
    await refreshPaymentView(billId)
  } catch {
    // F-8 双弹清理：拦截器已统一弹错，此处仅收敛 deleting 态
  } finally {
    deletingId.value = null
  }
}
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
.tz-tip {
  margin-left: 6px;
  font-size: 12px;
  color: var(--text-secondary);
}
.pay-tip {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.6;
}
</style>
