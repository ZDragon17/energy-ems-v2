<template>
  <PageContainer>
    <template #title>收益结算</template>
    <template #description>虚拟电厂月度收益结算（容量补偿 + 电量补偿）</template>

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
        <el-table-column label="站点名称" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ signingLabel(row.signingId) }}</template>
        </el-table-column>
        <el-table-column label="容量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.capacityCompensation) }}</template>
        </el-table-column>
        <el-table-column label="电量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.energyCompensation) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="110">
          <template #default="{ row }">{{ fmtMoney(row.total) }}</template>
        </el-table-column>
        <el-table-column prop="period" label="结算月份" width="100" />
      </ProTable>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatCard from '@/components/StatCard.vue'
import { fmtMoney } from '@/utils/format'
import { listSettlements, listSignings, type VppSettlement, type VppSigning } from '@/api/vpp'
import { listSites, type Site } from '@/api/site'

const tableRef = ref<InstanceType<typeof ProTable>>()
const month = ref('')
const sites = ref<Site[]>([])
const signings = ref<VppSigning[]>([])
/** 当月筛选后的全量记录（汇总卡与分页 total 的共同口径） */
const filtered = ref<VppSettlement[]>([])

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
</script>
