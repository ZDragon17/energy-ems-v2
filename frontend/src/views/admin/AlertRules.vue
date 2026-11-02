<template>
  <PageContainer>
    <template #title>告警规则</template>
    <template #description>遥测阈值规则配置，命中后进入告警中心</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建规则</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadRules">
      <template #search>
        <el-select
          v-model="siteId"
          placeholder="全部站点"
          clearable
          style="width: 220px"
          @change="refresh"
        >
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
      </template>

      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="站点" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ siteName(row.siteId) }}</template>
      </el-table-column>
      <el-table-column label="设备" width="90">
        <template #default="{ row }">{{ row.deviceId ? `#${row.deviceId}` : '全部' }}</template>
      </el-table-column>
      <el-table-column prop="metric" label="指标" width="130" />
      <el-table-column label="条件" width="160">
        <template #default="{ row }">
          {{ OP_LABELS[row.op] ?? row.op }} {{ row.threshold }}
        </template>
      </el-table-column>
      <el-table-column label="级别" width="90">
        <template #default="{ row }">
          <StatusTag :value="row.level" />
        </template>
      </el-table-column>
      <el-table-column prop="messageTpl" label="告警文案模板" min-width="200" show-overflow-tooltip />
      <el-table-column label="启用" width="80">
        <template #default="{ row }">
          <!-- 无独立 toggle 端点：启停即调 PUT 更新 enabled 字段 -->
          <el-switch
            :model-value="row.enabled"
            :active-value="1"
            :inactive-value="0"
            @change="(v: number | string | boolean) => onToggle(row, v)"
          />
        </template>
      </el-table-column>
      <el-table-column label="静默" width="110">
        <template #default="{ row }">
          <!-- Redis TTL 静默：后端 AlertSilenceService，到期自动恢复 -->
          <el-tag v-if="silencedIds.has(row.id)" type="warning" size="small" disable-transitions>
            静默中
          </el-tag>
          <el-dropdown v-else @command="(min: number) => onSilence(row, min)">
            <el-button size="small" link type="primary">静默</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-for="o in SILENCE_OPTIONS" :key="o.value" :command="o.value">
                  {{ o.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="openDialog(row)">编辑</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑规则' : '新建规则'" width="520px">
      <el-form :model="form" label-width="100px">
        <el-form-item label="站点">
          <el-select v-model="form.siteId" placeholder="全部站点" clearable style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="设备ID">
          <el-input-number v-model="form.deviceId" :min="1" controls-position="right" placeholder="留空=站点下全部设备" />
        </el-form-item>
        <el-form-item label="指标" required>
          <el-input v-model="form.metric" placeholder="如 soc / powerKw / cellTempMax" />
        </el-form-item>
        <el-form-item label="比较条件" required>
          <el-select v-model="form.op" style="width: 140px">
            <el-option v-for="(label, op) in OP_LABELS" :key="op" :label="label" :value="op" />
          </el-select>
          <el-input-number
            v-model="form.threshold"
            controls-position="right"
            placeholder="阈值"
            style="margin-left: 8px"
          />
        </el-form-item>
        <el-form-item label="告警级别" required>
          <el-select v-model="form.level" style="width: 140px">
            <el-option label="紧急" value="urgent" />
            <el-option label="重要" value="important" />
            <el-option label="提示" value="info" />
          </el-select>
        </el-form-item>
        <el-form-item label="文案模板">
          <el-input
            v-model="form.messageTpl"
            type="textarea"
            :rows="2"
            placeholder="可用占位符 {metric} {value} {op} {threshold}，留空用默认文案"
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="onSave">保存</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import {
  listAlertRules,
  createAlertRule,
  updateAlertRule,
  deleteAlertRule,
  type AlertRule
} from '@/api/alertRule'
import { SILENCE_OPTIONS, silenceRule, listActiveSilence } from '@/api/alertSilence'
import { listSites, type Site } from '@/api/site'

// 后端 AlertEvaluator 仅支持 gt / lt / eq 三种比较符
const OP_LABELS: Record<string, string> = { gt: '大于', lt: '小于', eq: '等于' }

const tableRef = ref<InstanceType<typeof ProTable>>()
const siteId = ref<number | undefined>()
const sites = ref<Site[]>([])
const dialogVisible = ref(false)
const form = reactive<Partial<AlertRule>>({})

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
  refreshSilenced()
})

// ---- 告警静默（后端 /alert/silence，Redis TTL 到期自动解除）----
const silencedIds = ref(new Set<number>())

async function refreshSilenced() {
  try {
    const ids = (await listActiveSilence()) || []
    silencedIds.value = new Set(ids)
  } catch {
    /* 静默状态拉取失败不阻断规则列表：仅“静默中”标记缺失 */
  }
}

async function onSilence(row: AlertRule, minutes: number) {
  await silenceRule(row.id, minutes)
  ElMessage.success(`规则已静默 ${minutes} 分钟，期间不再产生新告警`)
  await refreshSilenced()
}

function siteName(siteId?: number): string {
  if (siteId == null) return '全部'
  return sites.value.find((s) => s.id === siteId)?.name ?? `#${siteId}`
}

/** 后端裸数组非分页：按站点过滤后客户端切片 */
async function loadRules(params: { page: number; size: number }) {
  const all = (await listAlertRules(siteId.value)) || []
  const from = (params.page - 1) * params.size
  return { records: all.slice(from, from + params.size), total: all.length }
}

function refresh() {
  tableRef.value?.refresh()
}

function openDialog(row?: AlertRule) {
  if (row) {
    Object.assign(form, row)
  } else {
    Object.assign(form, {
      id: undefined,
      siteId: undefined,
      deviceId: undefined,
      metric: '',
      op: 'gt',
      threshold: undefined,
      level: 'important',
      messageTpl: '',
      enabled: 1
    })
  }
  dialogVisible.value = true
}

async function onSave() {
  if (!form.metric || !form.op || form.threshold == null || !form.level) {
    ElMessage.warning('请填写指标、比较条件与告警级别')
    return
  }
  if (form.id) await updateAlertRule(form.id, form)
  else await createAlertRule(form)
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onToggle(row: AlertRule, value: number | string | boolean) {
  await updateAlertRule(row.id, { ...row, enabled: Number(value) })
  ElMessage.success(Number(value) === 1 ? '规则已启用' : '规则已停用')
  tableRef.value?.reload()
}

async function onDelete(row: AlertRule) {
  await ElMessageBox.confirm(`确认删除规则「${row.metric} ${row.op} ${row.threshold}」？`, '提示', {
    type: 'warning'
  })
  await deleteAlertRule(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>
