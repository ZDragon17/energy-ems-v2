<template>
  <PageContainer>
    <template #title>调度记录</template>
    <template #description>虚拟电厂响应调度的执行历史</template>
    <template #actions>
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">新建调度</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadDispatches">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点名称" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ signingLabel(row.signingId) }}</template>
      </el-table-column>
      <el-table-column label="削峰功率(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.reductionKw) }}</template>
      </el-table-column>
      <el-table-column label="响应时长(h)" width="110">
        <template #default="{ row }">{{ fmtNum(row.hours) }}</template>
      </el-table-column>
      <el-table-column label="调度日期" width="120">
        <template #default="{ row }">{{ row.dispatchDate || '--' }}</template>
      </el-table-column>
      <el-table-column label="备注" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">{{ row.remark || '--' }}</template>
      </el-table-column>
    </ProTable>

    <!-- 新建调度（后端 POST /vpp/dispatches 仅管理员；削峰不得超签约可调容量） -->
    <el-dialog v-model="dialogVisible" title="新建调度" width="480px">
      <el-form :model="form" label-width="110px">
        <el-form-item label="签约" required>
          <el-select v-model="form.signingId" placeholder="选择签约" style="width: 100%">
            <el-option
              v-for="s in signings"
              :key="s.id"
              :label="`${siteName(s.siteId)} · 可调 ${fmtNum(s.adjustableKw, 0)}kW`"
              :value="s.id"
            />
          </el-select>
          <div v-if="selectedSigning" class="form-hint">签约期：{{ selectedSigning.startDate || '--' }} ~ {{ selectedSigning.endDate || '--' }}</div>
        </el-form-item>
        <el-form-item label="调度日期" required>
          <el-date-picker v-model="form.dispatchDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
          <div v-if="selectedSigning" class="form-hint">须在签约期内（超期后端同样会校验）</div>
        </el-form-item>
        <el-form-item label="削峰功率(kW)" required>
          <el-input-number v-model="form.reductionKw" :min="0" controls-position="right" style="width: 180px" />
          <div v-if="selectedSigning" class="form-hint">不得超过签约可调容量 {{ fmtNum(selectedSigning.adjustableKw) }} kW</div>
        </el-form-item>
        <el-form-item label="响应时长(h)" required>
          <el-input-number v-model="form.hours" :min="0" :precision="1" :step="0.5" controls-position="right" style="width: 180px" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">提交</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import { fmtNum } from '@/utils/format'
import { listDispatches, listSignings, createDispatch, type VppSigning } from '@/api/vpp'
import { listSites, type Site } from '@/api/site'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const tableRef = ref<InstanceType<typeof ProTable>>()
const sites = ref<Site[]>([])
const signings = ref<VppSigning[]>([])
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive({
  signingId: undefined as number | undefined,
  dispatchDate: '',
  reductionKw: undefined as number | undefined,
  hours: undefined as number | undefined,
  remark: ''
})

const selectedSigning = computed(() => signings.value.find((s) => s.id === form.signingId))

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

function siteName(siteId?: number): string {
  return sites.value.find((s) => s.id === siteId)?.name ?? (siteId == null ? '--' : `#${siteId}`)
}

function signingLabel(signingId: number): string {
  const signing = signings.value.find((s) => s.id === signingId)
  if (!signing) return `#${signingId}`
  return sites.value.find((s) => s.id === signing.siteId)?.name ?? `#${signing.siteId}`
}

/** 后端裸数组非分页：客户端切片，按调度日期倒序 */
async function loadDispatches(params: { page: number; size: number }) {
  const rows = await listDispatches()
  rows.sort((a, b) => (a.dispatchDate < b.dispatchDate ? 1 : -1))
  const start = (params.page - 1) * params.size
  return { records: rows.slice(start, start + params.size), total: rows.length }
}

function openDialog() {
  Object.assign(form, {
    signingId: undefined,
    dispatchDate: '',
    reductionKw: undefined,
    hours: undefined,
    remark: ''
  })
  dialogVisible.value = true
}

async function onSave() {
  const signing = selectedSigning.value
  if (!form.signingId || !form.dispatchDate || form.reductionKw == null || form.hours == null) {
    ElMessage.warning('请补全签约、调度日期、削峰功率与响应时长')
    return
  }
  // 后端要求削峰功率 > 0，0 值会被驳回
  if (form.reductionKw <= 0) {
    ElMessage.warning('削峰功率必须大于 0')
    return
  }
  if (signing && signing.adjustableKw != null && form.reductionKw > signing.adjustableKw) {
    ElMessage.warning(`削峰功率不得超过签约可调容量 ${fmtNum(signing.adjustableKw)} kW`)
    return
  }
  if (
    signing &&
    ((signing.startDate && form.dispatchDate < signing.startDate) ||
      (signing.endDate && form.dispatchDate > signing.endDate))
  ) {
    ElMessage.warning('调度日期须在签约期内')
    return
  }
  saving.value = true
  try {
    await createDispatch({
      signingId: form.signingId,
      dispatchDate: form.dispatchDate,
      reductionKw: form.reductionKw,
      hours: form.hours,
      remark: form.remark || undefined
    })
    ElMessage.success('调度已创建')
    dialogVisible.value = false
    tableRef.value?.reload()
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.form-hint {
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
