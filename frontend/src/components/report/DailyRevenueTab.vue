<template>
  <div class="tab-card">
    <div class="tab-tip">
      日收益构成（套利/需量节省/充电电费/服务费）。重算会删除并重写该站点该日已有记录，
      金额相关操作请先与业务对账。
    </div>

    <ProTable ref="tableRef" :loader="loadRevenue">
      <template #search>
        <el-select
          v-model="query.siteId"
          placeholder="全部站点"
          clearable
          style="width: 170px"
          @change="refresh"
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
          @change="refresh"
        />
        <el-button
          v-if="isAdmin"
          type="warning"
          size="small"
          style="margin-left: 8px"
          @click="recalcVisible = true"
        >重算某日收益</el-button>
      </template>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点" min-width="140">
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column prop="revenueDate" label="日期" width="120" />
      <el-table-column label="套利(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.arbitrageFee) }}</template>
      </el-table-column>
      <el-table-column label="需量节省(元)" width="120" align="right">
        <template #default="{ row }">{{ fmtMoney(row.demandSaveFee) }}</template>
      </el-table-column>
      <el-table-column label="充电电费(元)" width="120" align="right">
        <template #default="{ row }">{{ fmtMoney(row.chargeFee) }}</template>
      </el-table-column>
      <el-table-column label="服务费(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.serviceFee) }}</template>
      </el-table-column>
      <el-table-column label="合计(元)" width="110" align="right">
        <template #default="{ row }">{{ fmtMoney(row.total) }}</template>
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

    <FormDrawer v-model="recalcVisible" title="重算日收益" :size="420" :loading="recalcing" confirm-text="确认重算" @submit="onRecalc">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="重算会先删除该站点该日全部收益记录再重写"
        description="历史收益数字会变化，属金额口径操作；请确认重算依据（如修复了定价或遥测）。"
        style="margin-bottom: 12px"
      />
      <el-form label-position="top">
        <el-form-item label="站点" required>
          <el-select v-model="recalcForm.siteId" placeholder="选择站点" style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="日期" required>
          <el-date-picker v-model="recalcForm.date" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
      </el-form>
    </FormDrawer>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import ProTable from '@/components/ProTable.vue'
import { fmtMoney } from '@/utils/format'
import { pageDailyRevenue, calculateDailyRevenue, type RevenueDaily } from '@/api/dailyRevenue'
import { useSiteOptions } from './useSiteOptions'
import { useUserStore } from '@/stores/user'

const { sites, siteName } = useSiteOptions()
const userStore = useUserStore()
// 重算是删除+重写的金额操作，仅管理员入口
const isAdmin = computed(() => userStore.isAdmin)

const tableRef = ref<InstanceType<typeof ProTable>>()
const query = reactive<{ siteId?: number }>({})
const dateRange = ref<[string, string] | null>(null)

async function loadRevenue(params: { page: number; size: number }) {
  return pageDailyRevenue({
    siteId: query.siteId,
    start: dateRange.value?.[0],
    end: dateRange.value?.[1],
    page: params.page,
    size: params.size
  }) as Promise<{ records?: RevenueDaily[]; total?: number }>
}

function refresh() {
  tableRef.value?.refresh()
}

const recalcVisible = ref(false)
const recalcing = ref(false)
const recalcForm = reactive<{ siteId?: number; date?: string }>({})

async function onRecalc() {
  if (!recalcForm.siteId || !recalcForm.date) {
    ElMessage.warning('请选择站点与日期')
    return
  }
  // 两级确认：删除+重写金额数据，明确影响范围。
  // 复审 R8-P2-6：取消即 reject，兜 .catch 防未处理 Promise 拒绝噪音（BillAdminTab 同款）
  const confirmed = await ElMessageBox.confirm(
    `即将删除并重写站点 #${recalcForm.siteId} 在 ${recalcForm.date} 的全部日收益记录（套利/需量节省/充电电费/服务费/合计）。此操作不可逆，请确认重算依据（如修复定价/遥测）。`,
    '二次确认：重算日收益',
    { type: 'warning', confirmButtonText: '确认重算', cancelButtonText: '取消' }
  ).catch(() => false)
  if (!confirmed) return
  recalcing.value = true
  try {
    await calculateDailyRevenue({ siteId: recalcForm.siteId, date: recalcForm.date })
    ElMessage.success('重算完成')
    recalcVisible.value = false
    refresh()
  } catch (e) {
    // 复审 CT-02：封账月 409（收益不可重写）/超保留期 422 在全局 toast 节流窗口内
    // 可能被吞，本地兜底显式提示
    ElMessage.error(e instanceof Error ? e.message : '重算失败，请稍后重试')
  } finally {
    recalcing.value = false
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
</style>
