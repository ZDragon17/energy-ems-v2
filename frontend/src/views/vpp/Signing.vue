<template>
  <PageContainer>
    <template #title>签约管理</template>
    <template #description>虚拟电厂可调资源签约档案</template>
    <template #actions>
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">新建签约</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadSignings">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点名称" min-width="190" show-overflow-tooltip>
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column label="可调容量(kW)" width="130">
        <template #default="{ row }">{{ fmtNum(row.adjustableKw) }}</template>
      </el-table-column>
      <el-table-column label="容量单价(元/kW·月)" width="150">
        <template #default="{ row }">{{ row.capacityPricePerKw == null ? '默认价' : fmtNum(row.capacityPricePerKw) }}</template>
      </el-table-column>
      <el-table-column label="电量单价(元/kWh)" width="140">
        <template #default="{ row }">{{ row.energyPricePerKwh == null ? '默认价' : fmtNum(row.energyPricePerKwh, 4) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <!-- 直传后端枚举（signed/terminated），不再把已解约折叠成未签约（STATUS_MAP 有中文映射） -->
          <StatusTag :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="签约日期" width="120">
        <template #default="{ row }">{{ row.startDate || '--' }}</template>
      </el-table-column>
      <el-table-column label="到期日期" width="120">
        <template #default="{ row }">{{ row.endDate || '--' }}</template>
      </el-table-column>
      <el-table-column v-if="isAdmin" label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === 'signed'" size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
          <!-- 解约（V62 端点已存在但此前无 UI 入口——R61 实测补齐） -->
          <el-button v-if="row.status === 'signed'" size="small" link type="warning" @click="onTerminate(row)">解约</el-button>
          <el-button v-if="row.status !== 'signed'" size="small" link disabled>已解约</el-button>
          <el-button v-if="row.status === 'signed'" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <!-- 签约新建/编辑（后端 POST/PUT /vpp/signings 仅管理员） -->
    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑签约' : '新建签约'"
      :size="480"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="站点" required>
          <el-select v-model="form.siteId" style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="可调容量(kW)" required>
          <el-input-number v-model="form.adjustableKw" :min="0" controls-position="right" style="width: 100%" />
        </el-form-item>
        <el-form-item label="容量单价">
          <el-input-number v-model="form.capacityPricePerKw" :min="0" :precision="2" controls-position="right" style="width: 100%" />
          <div class="price-hint">元/kW·月；留空按历史默认价 15 元/kW·月结算</div>
        </el-form-item>
        <el-form-item label="电量单价">
          <el-input-number v-model="form.energyPricePerKwh" :min="0" :precision="4" controls-position="right" style="width: 100%" />
          <div class="price-hint">元/kWh；留空按历史默认价 0.5 元/kWh 结算</div>
        </el-form-item>
        <el-form-item label="签约期">
          <el-date-picker
            v-model="signingRange"
            type="daterange"
            value-format="YYYY-MM-DD"
            start-placeholder="开始日期"
            end-placeholder="到期日期"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="form.status" style="width: 100%">
            <el-option label="已签约" value="signed" />
            <el-option label="未签约" value="unsigned" />
          </el-select>
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import {
  listSignings,
  createSigning,
  updateSigning,
  deleteSigning,
  terminateSigning,
  type VppSigning
} from '@/api/vpp'
import { listSites, type Site } from '@/api/site'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const tableRef = ref<InstanceType<typeof ProTable>>()
const sites = ref<Site[]>([])
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive<Partial<VppSigning>>({})
const signingRange = ref<[string, string] | null>(null)

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
})

function siteName(siteId?: number): string {
  return sites.value.find((s) => s.id === siteId)?.name ?? (siteId == null ? '--' : `#${siteId}`)
}

/** 后端裸数组非分页：客户端切片（签约数据量小，全量拉取可接受） */
async function loadSignings(params: { page: number; size: number }) {
  const rows = await listSignings()
  const start = (params.page - 1) * params.size
  return { records: rows.slice(start, start + params.size), total: rows.length }
}

function openDialog(row?: VppSigning) {
  if (row) {
    // 编辑保留后端原 status（含 terminated）：硬编码回写会把已解约签约静默复活为 signed
    Object.assign(form, row)
    signingRange.value = row.startDate && row.endDate ? [row.startDate, row.endDate] : null
  } else {
    Object.assign(form, {
      id: undefined,
      siteId: undefined,
      adjustableKw: undefined,
      capacityPricePerKw: undefined,
      energyPricePerKwh: undefined,
      startDate: undefined,
      endDate: undefined,
      status: 'signed'
    })
    signingRange.value = null
  }
  dialogVisible.value = true
}

async function onSave() {
  if (form.siteId == null || form.adjustableKw == null) {
    ElMessage.warning('请选择站点并填写可调容量')
    return
  }
  // 签约期必填（R38 实测）：无日期的签约在结算页永远「-- ~ --」且被期间校验拒绝，产生死数据
  if (!signingRange.value?.[0] || !signingRange.value?.[1]) {
    ElMessage.warning('请选择签约起止日期')
    return
  }
  saving.value = true
  try {
    const payload: Partial<VppSigning> = {
      ...form,
      startDate: signingRange.value?.[0],
      endDate: signingRange.value?.[1]
    }
    if (form.id) await updateSigning(form.id, payload)
    else await createSigning(payload)
    ElMessage.success('保存成功')
    dialogVisible.value = false
    tableReload()
  } finally {
    saving.value = false
  }
}

function tableReload() {
  tableRef.value?.reload()
}

async function onDelete(row: VppSigning) {
  await ElMessageBox.confirm(`确认删除签约（站点：${siteName(row.siteId)}）？`, '提示', { type: 'warning' })
  await deleteSigning(row.id)
  ElMessage.success('已删除')
  tableReload()
}

/** 解约（V62）：生效日 + 原因必填；行锁幂等、有调度/结算历史禁删但可解约 */
async function onTerminate(row: VppSigning) {
  const { value } = await ElMessageBox.prompt(
    `解约「${siteName(row.siteId)}」签约。请输入生效日期（yyyy-MM-dd，不早于起约日、不晚于今天）：`,
    '解约确认',
    {
      type: 'warning',
      inputValue: new Date().toISOString().slice(0, 10),
      inputPattern: /^\d{4}-\d{2}-\d{2}$/,
      inputErrorMessage: '生效日期格式应为 yyyy-MM-dd',
      confirmButtonText: '解约'
    }
  )
  const { value: reason } = await ElMessageBox.prompt('请输入解约原因（必填，1-255 字）：', '解约原因', {
    inputPattern: /^.{1,255}$/,
    inputErrorMessage: '原因不能为空且不超过 255 字',
    confirmButtonText: '确认'
  })
  await terminateSigning(row.id, { effectiveDate: value, reason })
  ElMessage.success('已解约，生效日之后不再参与调度与结算')
  tableReload()
}
</script>

<style scoped>
/* 单价输入下方的兜底价说明 */
.price-hint {
  width: 100%;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
