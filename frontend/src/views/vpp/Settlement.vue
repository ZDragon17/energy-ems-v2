<template>
  <PageContainer>
    <template #title>收益结算</template>
    <template #description>虚拟电厂月度收益结算（容量补偿 + 电量补偿）</template>

    <!-- 汇总口径：当前页数据的合计（后端无汇总接口，页面不作全量假汇总） -->
    <el-row :gutter="16">
      <el-col :span="6">
        <StatCard label="容量补偿" :value="fmtMoney(summary.capacityFee)" prefix="¥" icon="Coin" tone="brand" />
      </el-col>
      <el-col :span="6">
        <StatCard label="电量补偿" :value="fmtMoney(summary.energyFee)" prefix="¥" icon="Coin" tone="success" />
      </el-col>
      <el-col :span="6">
        <StatCard label="合计收益" :value="fmtMoney(summary.total)" prefix="¥" icon="Money" tone="warning" />
      </el-col>
      <el-col :span="6">
        <StatCard label="本页笔数" :value="summary.count" icon="Document" tone="brand" />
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
        <el-table-column prop="siteName" label="站点名称" min-width="180" show-overflow-tooltip />
        <el-table-column label="容量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.capacityFee) }}</template>
        </el-table-column>
        <el-table-column label="电量补偿(元)" width="120">
          <template #default="{ row }">{{ fmtMoney(row.energyFee) }}</template>
        </el-table-column>
        <el-table-column label="合计(元)" width="110">
          <template #default="{ row }">{{ fmtMoney(row.total) }}</template>
        </el-table-column>
        <el-table-column prop="month" label="结算月份" width="100" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <StatusTag :value="row.status === 'paid' ? 'settled' : 'unsettled'" />
          </template>
        </el-table-column>
      </ProTable>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatCard from '@/components/StatCard.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtMoney } from '@/utils/format'
import request from '@/api/request'

interface SettlementItem {
  id: number
  siteName: string
  capacityFee: number
  energyFee: number
  total: number
  month: string
  status: string
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const month = ref('')
const pageRows = ref<SettlementItem[]>([])

async function loadSettlements(params: { page: number; size: number }) {
  const res = await request.get<unknown, { records?: SettlementItem[]; list?: SettlementItem[]; total?: number }>(
    '/vpp/settlements', { params: { page: params.page, size: params.size } }
  )
  const rows = (res?.records ?? res?.list ?? []) as SettlementItem[]
  // 结算月份为客户端过滤（后端列表接口无 month 参数）；汇总卡口径 = 过滤后的当前页
  const filtered = month.value ? rows.filter((r) => r.month === month.value) : rows
  pageRows.value = filtered
  if (month.value) {
    return { records: filtered, total: filtered.length }
  }
  return res as { records?: unknown[]; total?: number }
}

const summary = computed(() => ({
  capacityFee: pageRows.value.reduce((s, r) => s + (r.capacityFee ?? 0), 0),
  energyFee: pageRows.value.reduce((s, r) => s + (r.energyFee ?? 0), 0),
  total: pageRows.value.reduce((s, r) => s + (r.total ?? 0), 0),
  count: pageRows.value.length
}))

function refresh() {
  tableRef.value?.refresh()
}
</script>
