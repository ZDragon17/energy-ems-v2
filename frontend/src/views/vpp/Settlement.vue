<template>
  <PageContainer>
    <template #title>收益结算</template>
    <template #description>虚拟电厂月度收益结算（容量补偿 + 电量补偿）</template>
    <template #actions>
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">生成结算</el-button>
    </template>

    <!-- 汇总口径：当月筛选后的全量数据合计（非当前页切片） -->
    <el-row :gutter="16">
      <el-col :span="6">
        <StatCard label="容量补偿" :value="fmtMoney(summary.capacityCompensation)" prefix="¥" icon="Coin" tone="brand" />
      </el-col>
      <el-col :span="6">
        <StatCard label="电量补偿" :value="fmtMoney(summary.energyCompensation)" prefix="¥" icon="Coin" tone="success" />
      </el-col>
      <el-col :span="6">
        <StatCard label="合计收益" :value="fmtMoney(summary.total)" prefix="¥" icon="Money" tone="warning" />
      </el-col>
      <el-col :span="6">
        <StatCard label="结算笔数" :value="summary.count" icon="Document" tone="brand" />
      </el-col>
    </el-row>

    <div style="margin-top: 16px">
      <ProTable ref="tableRef" :loader="loadSettlements">
        <template #search>
          <el-date-picker
            v-model="month"
            type="month"
            placeholder="按结算月筛选"
            clearable
            style="width: 160px"
            value-format="YYYY-MM"
            @change="refresh"
          />
        </template>

        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="站点名称" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ signingLabel(row.signingId) }}</template>
        </el-table-column>
        <!-- 结算月份是定位一笔结算的主键信息，放在站点之后，窄屏横向滚动时也不会被单价列挤出视野 -->
        <el-table-column prop="period" label="结算月份" width="100" />
        <el-table-column label="容量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.capacityCompensation) }}</template>
        </el-table-column>
        <el-table-column label="电量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.energyCompensation) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="110">
          <template #default="{ row }">{{ fmtMoney(row.total) }}</template>
        </el-table-column>
        <el-table-column label="容量单价(元/kW·月)" width="150">
          <template #default="{ row }">{{ fmtNum(row.capacityPriceUsed) }}</template>
        </el-table-column>
        <el-table-column label="电量单价(元/kWh)" width="140">
          <template #default="{ row }">{{ fmtNum(row.energyPriceUsed, 4) }}</template>
        </el-table-column>
        <el-table-column label="单价来源" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.priceSource === 'fallback'" type="warning">默认价</el-tag>
            <el-tag v-else-if="row.priceSource === 'signing'" type="success">签约价</el-tag>
            <span v-else>--</span>
          </template>
        </el-table-column>
      </ProTable>
    </div>

    <!-- 生成结算（后端 POST /vpp/settlements/{signingId}?period=yyyy-MM，同签约同月不可重复） -->
    <el-dialog v-model="dialogVisible" title="生成结算" width="440px">
      <el-form :model="form" label-width="100px">
        <el-form-item label="签约" required>
          <el-select v-model="form.signingId" placeholder="选择签约" style="width: 100%">
            <el-option
              v-for="s in signings"
              :key="s.id"
              :label="`${signingLabel(s.id)} · ${s.startDate || '--'} ~ ${s.endDate || '--'}`"
              :value="s.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="结算月份" required>
          <el-date-picker v-model="form.period" type="month" value-format="YYYY-MM" placeholder="yyyy-MM" style="width: 100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSettle">生成</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatCard from '@/components/StatCard.vue'
import { fmtMoney, fmtNum } from '@/utils/format'
import {
  listSettlements,
  listSignings,
  createSettlement,
  type VppSettlement,
  type VppSigning
} from '@/api/vpp'
import { listSites, type Site } from '@/api/site'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const tableRef = ref<InstanceType<typeof ProTable>>()
const month = ref('')
const sites = ref<Site[]>([])
const signings = ref<VppSigning[]>([])
/** 当月筛选后的全量记录（汇总卡与分页 total 的共同口径） */
const filtered = ref<VppSettlement[]>([])

const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive({ signingId: undefined as number | undefined, period: '' })

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
  listSignings()
    .then((rows) => {
      signings.value = rows
    })
    .catch(() => { /* 签约映射缺失时降级 #id */ })
})

function signingLabel(signingId: number): string {
  const signing = signings.value.find((s) => s.id === signingId)
  if (!signing) return `#${signingId}`
  return sites.value.find((s) => s.id === signing.siteId)?.name ?? `#${signing.siteId}`
}

/**
 * 月筛选在服务端全量裸数组上做（后端无 month 参数），再客户端切片——
 * total 与汇总卡都基于筛选后全量，跨页同月记录不丢（修复假 total）。
 */
async function loadSettlements(params: { page: number; size: number }) {
  const rows = await listSettlements()
  const hit = month.value ? rows.filter((r) => r.period === month.value) : rows
  hit.sort((a, b) => (a.period < b.period ? 1 : -1))
  filtered.value = hit
  const start = (params.page - 1) * params.size
  return { records: hit.slice(start, start + params.size), total: hit.length }
}

const summary = computed(() => ({
  capacityCompensation: filtered.value.reduce((s, r) => s + (r.capacityCompensation ?? 0), 0),
  energyCompensation: filtered.value.reduce((s, r) => s + (r.energyCompensation ?? 0), 0),
  total: filtered.value.reduce((s, r) => s + (r.total ?? 0), 0),
  count: filtered.value.length
}))

function refresh() {
  tableRef.value?.refresh()
}

function openDialog() {
  Object.assign(form, { signingId: undefined, period: month.value || '' })
  dialogVisible.value = true
}

async function onSettle() {
  if (!form.signingId || !form.period) {
    ElMessage.warning('请选择签约与结算月份')
    return
  }
  saving.value = true
  try {
    await createSettlement(form.signingId, form.period)
    ElMessage.success(`结算已生成（${form.period}）`)
    dialogVisible.value = false
    month.value = form.period
    refresh()
  } finally {
    saving.value = false
  }
}
</script>
