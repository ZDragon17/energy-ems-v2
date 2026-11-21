<template>
  <PageContainer>
    <template #title>告警规则模板</template>
    <template #description>平台维护的标准告警阈值规则，客户在「告警规则」页参考并一键引用</template>
    <template #actions>
      <el-button type="primary" @click="openDialog()">新建模板</el-button>
    </template>

    <ProTable ref="tableRef" :loader="loadTemplates">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="模板名称" min-width="160" />
      <el-table-column prop="metric" label="指标" width="130" />
      <el-table-column label="条件" width="160">
        <template #default="{ row }">
          {{ OP_LABELS[row.op] ?? row.op }} {{ row.threshold }}
        </template>
      </el-table-column>
      <el-table-column label="级别" width="100">
        <template #default="{ row }">
          <el-tag :type="row.level === 'urgent' ? 'danger' : row.level === 'important' ? 'warning' : 'info'" disable-transitions>
            {{ LEVEL_LABELS[row.level] ?? row.level }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="messageTpl" label="告警文案模板" min-width="200" show-overflow-tooltip />
      <el-table-column label="启用" width="80">
        <template #default="{ row }">
          <el-tag :type="row.enabled === 1 ? 'success' : 'info'" size="small" disable-transitions>
            {{ row.enabled === 1 ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
          <el-button size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑模板' : '新建模板'"
      :size="520"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="模板名称" required>
          <el-input v-model="form.name" placeholder="如 电池过放保护（SOC < 15%）" />
        </el-form-item>
        <el-form-item label="指标" required>
          <el-input v-model="form.metric" placeholder="如 soc / activePower / temperature" />
        </el-form-item>
        <el-form-item label="比较条件" required>
          <div class="cond-row">
            <el-select v-model="form.op" style="width: 120px">
              <el-option v-for="(label, op) in OP_LABELS" :key="op" :label="label" :value="op" />
            </el-select>
            <el-input-number
              v-model="form.threshold"
              controls-position="right"
              placeholder="阈值"
              style="flex: 1"
            />
          </div>
        </el-form-item>
        <el-form-item label="告警级别" required>
          <el-select v-model="form.level" style="width: 100%">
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
        <el-form-item label="默认启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import {
  listAlertRuleTemplates,
  createAlertRuleTemplate,
  updateAlertRuleTemplate,
  deleteAlertRuleTemplate,
  type AlertRule
} from '@/api/alertRule'

const OP_LABELS: Record<string, string> = { gt: '大于', lt: '小于', eq: '等于' }
const LEVEL_LABELS: Record<string, string> = { urgent: '紧急', important: '重要', info: '提示' }

const tableRef = ref<InstanceType<typeof ProTable>>()
const dialogVisible = ref(false)
const form = reactive<Partial<AlertRule>>({})

onMounted(() => {
  tableRef.value?.reload()
})

/** 后端裸数组：客户端切片 */
async function loadTemplates(params: { page: number; size: number }) {
  const all = (await listAlertRuleTemplates()) || []
  const from = (params.page - 1) * params.size
  return { records: all.slice(from, from + params.size), total: all.length }
}

const EMPTY_FORM: Partial<AlertRule> = {
  id: undefined,
  name: '',
  metric: '',
  op: 'gt',
  threshold: undefined,
  level: 'important',
  messageTpl: '',
  enabled: 1
}

function openDialog(row?: AlertRule) {
  for (const k of Object.keys(form) as (keyof AlertRule)[]) delete form[k]
  Object.assign(form, EMPTY_FORM, row ?? {})
  dialogVisible.value = true
}

const saving = ref(false)
async function onSave() {
  if (!form.name || !form.metric || !form.op || form.threshold == null || !form.level) {
    ElMessage.warning('请填写模板名称、指标、比较条件与告警级别')
    return
  }
  saving.value = true
  try {
    if (form.id) await updateAlertRuleTemplate(form.id, form)
    else await createAlertRuleTemplate(form)
  } catch {
    // 请求拦截器已提示具体错误；保持抽屉打开便于修改重试
    return
  } finally {
    saving.value = false
  }
  ElMessage.success('保存成功')
  dialogVisible.value = false
  tableRef.value?.reload()
}

async function onDelete(row: AlertRule) {
  await ElMessageBox.confirm(`确认删除模板「${row.name || row.metric}」？客户已引用的规则不受影响。`, '提示', {
    type: 'warning'
  })
  await deleteAlertRuleTemplate(row.id)
  ElMessage.success('已删除')
  tableRef.value?.reload()
}
</script>

<style scoped>
.cond-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}
</style>
