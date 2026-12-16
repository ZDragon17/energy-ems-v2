<template>
  <PageContainer>
    <template #title>告警规则</template>
    <template #description>遥测阈值规则配置，命中后进入告警中心</template>
    <template #actions>
      <el-button v-if="isAdmin" @click="channelsVisible = true">通知渠道</el-button>
      <el-button v-if="isAdmin" type="primary" @click="openDialog()">新建规则</el-button>
    </template>
    <AlertChannelsDialog v-model="channelsVisible" />

    <!-- 平台告警规则模板：客户参考 + 一键引用（平台侧维护，模板是平台权威配置） -->
    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div style="display: flex; align-items: center; gap: 10px">
          <span style="font-weight: 600">平台告警规则模板</span>
          <span style="color: var(--text-muted); font-size: 12px">平台维护的标准阈值规则，一键引用后按需调整</span>
        </div>
      </template>
      <el-empty v-if="!templates.length" description="暂无平台模板，可先自建规则" :image-size="56" />
      <div v-else class="tpl-grid">
        <div v-for="t in templates" :key="t.id" class="tpl-card">
          <div class="tpl-name">{{ t.name || `${t.metric} ${OP_LABELS[t.op] ?? t.op} ${t.threshold}` }}</div>
          <div class="tpl-meta">
            <el-tag size="small" :type="t.level === 'urgent' ? 'danger' : t.level === 'important' ? 'warning' : 'info'" disable-transitions>
              {{ LEVEL_LABELS[t.level] ?? t.level }}
            </el-tag>
            <span>{{ t.metric }} {{ OP_LABELS[t.op] ?? t.op }} {{ t.threshold }}</span>
          </div>
          <el-button size="small" type="primary" plain @click="openCopyTemplateDialog(t)">引用此模板</el-button>
        </div>
      </div>
    </el-card>

    <!-- 规则流图：自上而下匹配、命中即停；拖拽调序/跨泳道改站点，点击节点进编辑抽屉 -->
    <RuleFlow
      :rules="allRules"
      :site-names="siteNameMap"
      :silenced-ids="silencedIds"
      :can-write="isAdmin"
      @edit="openDialog"
      @commit="onCanvasCommit"
    />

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
      <el-table-column label="指标" width="200">
        <template #default="{ row }">
          <span>{{ row.metric }}</span>
          <!-- metricSourced=null=未计算（模板行）；false=当前无遥测/物模型/寄存器来源，
               设备尚未上报属正常态，数据到达后自动翻正（复审 P1-11） -->
          <el-tooltip v-if="row.metricSourced === false" content="该指标当前无数据来源（近30天遥测、物模型、寄存器映射均未声明），设备上报该指标前规则不会触发" placement="top">
            <el-tag type="warning" size="small" style="margin-left: 4px">待数据</el-tag>
          </el-tooltip>
        </template>
      </el-table-column>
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
      <el-table-column label="静默" width="130">
        <template #default="{ row }">
          <!-- Redis TTL 静默：后端 AlertSilenceService，到期自动恢复 -->
          <el-dropdown v-if="isAdmin && !silencedIds.has(row.id)" @command="(min: number) => onSilence(row, min)">
            <el-button size="small" link type="primary">静默</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-for="o in SILENCE_OPTIONS" :key="o.value" :command="o.value">
                  {{ o.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <template v-else>
            <el-tag type="warning" size="small" disable-transitions>
              静默中
            </el-tag>
            <el-button v-if="isAdmin" link size="small" type="warning" style="margin-left: 6px" @click="onClearSilence(row)">解除</el-button>
          </template>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openDialog(row)">编辑</el-button>
          <el-button v-if="isAdmin" size="small" link type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </ProTable>

    <FormDrawer
      v-model="dialogVisible"
      :title="form.id ? '编辑规则' : '新建规则'"
      :size="520"
      :loading="saving"
      @submit="onSave"
    >
      <el-form :model="form" label-position="top">
        <el-form-item label="站点">
          <el-select v-model="form.siteId" placeholder="全部站点" clearable style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="设备ID">
          <el-input-number
            v-model="form.deviceId"
            :min="1"
            controls-position="right"
            placeholder="留空=站点下全部设备"
            style="width: 100%"
          />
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
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="自动建工单">
          <el-switch v-model="form.autoWorkOrder" />
          <div class="form-hint">新告警产生时创建一张待派单工单。</div>
        </el-form-item>
      </el-form>
    </FormDrawer>

    <!-- 引用平台模板 → 本租户规则（默认全部站点兜底，可选指定站点） -->
    <el-dialog v-model="copyVisible" title="引用告警规则模板" width="420px" append-to-body>
      <el-form label-width="90px">
        <el-form-item label="模板">
          <span>{{ copyTarget?.name || (copyTarget ? `${copyTarget.metric} ${OP_LABELS[copyTarget.op] ?? copyTarget.op} ${copyTarget.threshold}` : '') }}</span>
        </el-form-item>
        <el-form-item label="目标站点">
          <el-select v-model="copySiteId" clearable style="width: 100%" placeholder="全部站点（默认）">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
          <div class="form-hint">留空 = 复制为全部站点兜底规则</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="copyVisible = false">取消</el-button>
        <el-button type="primary" :loading="copying" @click="onCopyTemplate">引用</el-button>
      </template>
    </el-dialog>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import ProTable from '@/components/ProTable.vue'
import StatusTag from '@/components/StatusTag.vue'
import {
  listAlertRules,
  createAlertRule,
  updateAlertRule,
  deleteAlertRule,
  reorderRules,
  listAlertRuleTemplates,
  copyAlertRuleTemplate,
  type AlertRule
} from '@/api/alertRule'
import RuleFlow from '@/components/alert/RuleFlow.vue'
import AlertChannelsDialog from '@/components/alert/AlertChannelsDialog.vue'
import { SILENCE_OPTIONS, silenceRule, listActiveSilence, clearSilence } from '@/api/alertSilence'
import { listSites, type Site } from '@/api/site'
import { useUserStore } from '@/stores/user'

// 后端 AlertEvaluator 仅支持 gt / lt / eq 三种比较符
const OP_LABELS: Record<string, string> = { gt: '大于', lt: '小于', eq: '等于' }
const LEVEL_LABELS: Record<string, string> = { urgent: '紧急', important: '重要', info: '提示' }

// ---- 平台告警规则模板（参考 + 一键引用） ----
const templates = ref<AlertRule[]>([])
const copyVisible = ref(false)
const channelsVisible = ref(false)
const copyTarget = ref<AlertRule | null>(null)
const copySiteId = ref<number | undefined>()
const copying = ref(false)

async function loadTemplates() {
  try {
    templates.value = (await listAlertRuleTemplates()) || []
  } catch {
    templates.value = []
  }
}

function openCopyTemplateDialog(t: AlertRule) {
  copyTarget.value = t
  copySiteId.value = undefined
  copyVisible.value = true
}

async function onCopyTemplate() {
  if (!copyTarget.value) return
  copying.value = true
  try {
    await copyAlertRuleTemplate(copyTarget.value.id, copySiteId.value)
    ElMessage.success('已引用为规则，可在上方画板/表格中调整')
    copyVisible.value = false
    tableRef.value?.reload()
  } finally {
    copying.value = false
  }
}

const tableRef = ref<InstanceType<typeof ProTable>>()
const siteId = ref<number | undefined>()
const sites = ref<Site[]>([])
const dialogVisible = ref(false)
/** 全量规则（供流图卡渲染；loader 每次同步刷新） */
const allRules = ref<AlertRule[]>([])
/** 站点名映射（SVG 内联取用方便） */
const siteNameMap = computed(() => {
  const m: Record<number, string> = {}
  for (const s of sites.value) m[s.id] = s.name
  return m
})
const form = reactive<Partial<AlertRule>>({})

onMounted(() => {
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级显示 #id */ })
  refreshSilenced()
  void loadTemplates()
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

/** 提前解除静默（R22 实测：误设静默只能干等 TTL，值班场景不可接受） */
async function onClearSilence(row: AlertRule) {
  await clearSilence(row.id)
  ElMessage.success('已解除静默，规则恢复产生新告警')
  await refreshSilenced()
}

function siteName(siteId?: number): string {
  if (siteId == null) return '全部'
  return sites.value.find((s) => s.id === siteId)?.name ?? `#${siteId}`
}

/**
 * 后端裸数组非分页：画板始终拿全量（排序提交须是全量 id，否则 sort 冲突），
 * 表格按站点在客户端过滤（与后端 list(siteId) 语义一致：只含该站点专属规则）后切片。
 */
async function loadRules(params: { page: number; size: number }) {
  const all = (await listAlertRules()) || []
  allRules.value = all
  const rows = siteId.value == null ? all : all.filter((r) => r.siteId === siteId.value)
  const from = (params.page - 1) * params.size
  return { records: rows.slice(from, from + params.size), total: rows.length }
}

function refresh() {
  tableRef.value?.refresh()
}

/**
 * 画板拖拽落点持久化：
 * - 跨泳道（目标站点 ≠ 原站点）→ 先改绑 siteId，再写排序；
 * - 泳道内 → 只写排序。
 * 两步是独立请求、非原子：改绑成功而排序失败时，刷新后以服务端真态为准（站点已改、顺序未改），
 * 下一次拖拽会重新归一化顺序。
 */
async function onCanvasCommit(payload: {
  orderedIds: number[]
  movedId: number
  newSiteId: number | null
}) {
  const { orderedIds, movedId, newSiteId } = payload
  const rule = allRules.value.find((r) => r.id === movedId)
  const rebind = !!rule && (rule.siteId ?? null) !== newSiteId
  // 取消 = 画布原样不动（画板不做乐观更新）
  if (rebind && !(await confirmDeviceRebind(rule!.deviceId, newSiteId))) return
  try {
    if (rule && rebind) {
      // siteId=null 表示改绑到「全部站点」泳道，必须显式发 null 清掉旧绑定
      await updateAlertRule(rule.id, { ...rule, siteId: newSiteId } as Partial<AlertRule>)
    }
    await reorderRules(orderedIds)
    // 后端阈值节点规则缓存 60 秒：新顺序/新绑定对之后上报的遥测最迟 1 分钟生效
    ElMessage.success('已保存，约 1 分钟内对新上报的遥测生效')
    refresh()
  } catch {
    // 请求拦截器已提示具体错误；刷新回到服务端真态
    refresh()
  }
}

/**
 * 限定了设备的规则改绑到别的站点：设备若不属于该站点将永不命中，先确认。
 * 画板拖拽与抽屉改站点共用这道护栏；返回 false = 用户取消。
 */
async function confirmDeviceRebind(deviceId: number | null | undefined, newSiteId: number | null | undefined) {
  if (deviceId == null || newSiteId == null) return true
  try {
    await ElMessageBox.confirm(
      `该规则限定了设备 #${deviceId}，改绑到「${siteName(newSiteId)}」后，若该设备不属于此站点将不再命中。确认改绑？`,
      '改绑站点',
      { type: 'warning', confirmButtonText: '确认改绑', cancelButtonText: '取消' }
    )
    return true
  } catch {
    return false
  }
}

const EMPTY_FORM: Partial<AlertRule> = {
  id: undefined,
  siteId: undefined,
  deviceId: undefined,
  metric: '',
  op: 'gt',
  threshold: undefined,
  level: 'important',
  messageTpl: '',
  enabled: 1,
  autoWorkOrder: false
}

function openDialog(row?: AlertRule) {
  // 先清空再赋值：后端对全部站点/无设备/无文案的规则省略这些字段，
  // 直接 assign 会残留上一条记录的站点，保存即被误改绑
  for (const k of Object.keys(form) as (keyof AlertRule)[]) delete form[k]
  Object.assign(form, EMPTY_FORM, row ?? {})
  dialogVisible.value = true
}

const saving = ref(false)
const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)
async function onSave() {
  if (!form.metric || !form.op || form.threshold == null || !form.level) {
    ElMessage.warning('请填写指标、比较条件与告警级别')
    return
  }
  // 抽屉里改站点与画板拖拽走同一道「限定设备改绑」确认
  const original = form.id ? allRules.value.find((r) => r.id === form.id) : undefined
  if (
    original &&
    (original.siteId ?? null) !== (form.siteId ?? null) &&
    !(await confirmDeviceRebind(form.deviceId, form.siteId))
  ) {
    return
  }
  saving.value = true
  try {
    if (form.id) await updateAlertRule(form.id, form)
    else await createAlertRule(form)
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

<style scoped>
/* 比较条件行：比较符 + 阈值横向排布（抽屉内通栏） */
.cond-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}
.tpl-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px;
}
.tpl-card {
  border: 1px solid var(--border-base);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.tpl-name {
  font-weight: 600;
}
.tpl-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--text-muted);
}
.form-hint {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
