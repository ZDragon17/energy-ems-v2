<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>VPP收益结算</span>
        <el-date-picker
          v-model="month"
          type="month"
          placeholder="选择月份"
          style="width: 140px"
        />
      </div>
    </template>

    <el-row :gutter="16" class="summary">
      <el-col :span="6">
        <el-statistic title="容量补偿(元)" :value="summary.capacityFee" />
      </el-col>
      <el-col :span="6">
        <el-statistic title="电量补偿(元)" :value="summary.energyFee" />
      </el-col>
      <el-col :span="6">
        <el-statistic title="合计收益(元)" :value="summary.total" />
      </el-col>
      <el-col :span="6">
        <el-statistic title="调度次数" :value="summary.dispatchCount" />
      </el-col>
    </el-row>

    <el-table :data="list" v-loading="loading" border style="margin-top: 20px">
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="siteName" label="站点名称" min-width="160" />
      <el-table-column prop="capacityFee" label="容量补偿(元)" width="130" />
      <el-table-column prop="energyFee" label="电量补偿(元)" width="130" />
      <el-table-column prop="total" label="合计(元)" width="120" />
      <el-table-column prop="month" label="结算月份" width="110" />
      <el-table-column prop="status" label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 'paid' ? 'success' : 'warning'">
            {{ row.status === 'paid' ? '已结算' : '待结算' }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      class="pager"
      v-model:current-page="page"
      v-model:page-size="pageSize"
      :total="total"
      layout="total, prev, pager, next"
    />
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import request, { type PageResult } from '@/api/request'

interface SettlementItem {
  id: number
  siteName: string
  capacityFee: number
  energyFee: number
  total: number
  month: string
  status: string
}

const list = ref<SettlementItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)
const month = ref('')

const summary = ref({
  capacityFee: 0,
  energyFee: 0,
  total: 0,
  dispatchCount: 0
})

async function loadData() {
  loading.value = true
  try {
    const res = await request.get<unknown, PageResult<SettlementItem>>('/vpp/settlements', { params: { page: page.value, size: pageSize.value } })
    list.value = res?.records || res?.list || []
    total.value = res?.total || 0
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadData()
})
</script>

<style scoped>
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.summary {
  background: #f8f9fa;
  padding: 16px;
  border-radius: 4px;
}
.pager {
  margin-top: 16px;
  justify-content: flex-end;
}
</style>
