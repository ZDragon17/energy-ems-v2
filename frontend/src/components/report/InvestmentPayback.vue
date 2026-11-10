<template>
  <div class="tab-card">
    <div class="tab-tip">回收期 = 初始投资 / 月均收益（向上取整）。初始投资取自站点台账，未配置的站点无法测算。</div>
    <el-table v-loading="loading || sitesLoading" :data="rows" border stripe>
      <el-table-column prop="siteName" label="站点" min-width="160" />
      <el-table-column label="初始投资(元)" min-width="140" align="right">
        <template #default="{ row }">{{ row.error ? '--' : fmtMoney(row.initialInvestment) }}</template>
      </el-table-column>
      <el-table-column label="月均收益(元)" min-width="140" align="right">
        <template #default="{ row }">{{ row.error ? '--' : fmtMoney(row.monthlyAverage) }}</template>
      </el-table-column>
      <el-table-column label="预计回收期" min-width="200">
        <template #default="{ row }">{{ paybackText(row) }}</template>
      </el-table-column>
      <el-table-column label="状态" min-width="260">
        <template #default="{ row }">
          <template v-if="row.error">
            <el-tag type="danger" disable-transitions>查询失败</el-tag>
            <span class="note">{{ row.error }}</span>
          </template>
          <template v-else-if="row.initialInvestment == null">
            <el-tag type="warning" disable-transitions>未配置</el-tag>
            <span class="note">{{ row.message || '站点未配置初始投资额' }}</span>
            <router-link to="/asset/sites" class="link">去配置台账</router-link>
          </template>
          <template v-else-if="row.paybackMonths == null">
            <el-tag type="info" disable-transitions>暂无法测算</el-tag>
            <span class="note">{{ row.message || '月均收益不大于 0，无法计算回收期' }}</span>
          </template>
          <el-tag v-else type="success" disable-transitions>已测算</el-tag>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty :image-size="64" :description="sitesError || '暂无可见站点'">
          <el-button v-if="sitesError" size="small" type="primary" @click="reloadSites">重试</el-button>
        </el-empty>
      </template>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { fmtMoney } from '@/utils/format'
import { getInvestment } from '@/api/investment'
import { useSiteOptions } from './useSiteOptions'

interface Row {
  siteId: number
  siteName: string
  initialInvestment: number | null
  monthlyAverage: number | null
  paybackMonths: number | null
  message: string | null
  /** 单站请求失败时的文案，不影响其他站点 */
  error: string
}

const { sites, loading: sitesLoading, error: sitesError, reload: reloadSites } = useSiteOptions()
const rows = ref<Row[]>([])
const loading = ref(false)

/** 月数换算为“X 年 Y 个月”并保留原月数，避免只看到一个难以感知的大月数 */
function paybackText(row: Row): string {
  if (row.error || row.paybackMonths == null) return '--'
  const m = row.paybackMonths
  const years = Math.floor(m / 12)
  const rest = m % 12
  const parts: string[] = []
  if (years > 0) parts.push(`${years} 年`)
  if (rest > 0 || years === 0) parts.push(`${rest} 个月`)
  return `${parts.join(' ')}（共 ${m} 个月）`
}

async function loadAll() {
  loading.value = true
  try {
    // allSettled：单站失败只影响该行
    const results = await Promise.allSettled(sites.value.map((s) => getInvestment(s.id)))
    rows.value = results.map((r, i) => {
      const site = sites.value[i]
      const base = { siteId: site.id, siteName: site.name }
      if (r.status === 'fulfilled') {
        const v = r.value
        return {
          ...base,
          initialInvestment: v.initialInvestment ?? null,
          monthlyAverage: v.monthlyAverage ?? null,
          paybackMonths: v.paybackMonths ?? null,
          message: v.message ?? null,
          error: ''
        }
      }
      const reason = r.reason
      return {
        ...base,
        initialInvestment: null,
        monthlyAverage: null,
        paybackMonths: null,
        message: null,
        error: reason instanceof Error ? reason.message : '请求失败'
      }
    })
  } finally {
    loading.value = false
  }
}

// 站点列表就绪后再逐站查询；站点列表重试成功同样会触发
watch(
  () => sitesLoading.value,
  (v) => {
    if (!v) void loadAll()
  }
)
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
.note {
  margin-left: 8px;
  color: var(--text-secondary);
  font-size: 12px;
}
.link {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-color-primary);
}
</style>
