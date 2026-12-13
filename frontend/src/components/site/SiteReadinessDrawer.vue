<template>
  <el-drawer v-model="visible" title="站点就绪度与投运签认" size="min(620px, 100vw)" @open="load" @closed="formVisible = false">
    <el-alert
      v-if="data"
      :type="data.ready ? 'success' : 'warning'"
      :closable="false"
      show-icon
      :title="data.ready ? '投运签认的基础检查已通过' : '投运签认的基础检查有缺项'"
      description="下方分别显示模拟演练和现场验收记录。"
      style="margin-bottom: 12px"
    />

    <el-skeleton v-if="loading" :rows="5" animated />
    <el-table v-else-if="data" :data="data.items" size="small">
      <el-table-column label="项目" width="120">
        <template #default="{ row }">{{ row.label }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag :type="STATUS_TYPE[row.status]" size="small" disable-transitions>
            {{ STATUS_TEXT[row.status] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="说明" min-width="200">
        <template #default="{ row }">
          {{ row.detail }}
          <el-button
            v-if="row.action"
            size="small"
            link
            type="primary"
            @click="goAction(row.action)"
          >去配置</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else description="无法加载检查结果" :image-size="56">
      <el-button @click="load">重试</el-button>
    </el-empty>

    <div v-if="data && !loading" class="signoffs">
      <el-descriptions v-for="entry in records" :key="entry.mode" :title="entry.label" :column="1" size="small" border>
        <el-descriptions-item label="签认状态">
          <el-tag v-if="entry.record" :type="entry.record.matchesConfig && data.ready ? 'success' : 'warning'">
            {{ !entry.record.matchesConfig ? '配置已变化，待复核' : data.ready ? '已签认' : '已签认，当前基础检查有缺项' }}
          </el-tag>
          <span v-else>待签认</span>
        </el-descriptions-item>
        <template v-if="entry.record">
          <el-descriptions-item label="时间 / 操作人">
            {{ formatTime(entry.record.signedAt) }} / #{{ entry.record.signedBy }}
          </el-descriptions-item>
          <el-descriptions-item label="计量读数时点">{{ formatTime(entry.record.meterSampleAt) }}</el-descriptions-item>
          <el-descriptions-item label="点表">{{ entry.record.pointsRef }}</el-descriptions-item>
          <el-descriptions-item label="计量及倍率">{{ entry.record.meteringRef }}</el-descriptions-item>
          <el-descriptions-item label="通知">{{ entry.record.notificationRef }}</el-descriptions-item>
          <el-descriptions-item label="PCS 口径">{{ pcsLabels[entry.record.pcsSemantics] }}</el-descriptions-item>
        </template>
      </el-descriptions>
      <div v-if="userStore.isAdmin">
        <el-button type="primary" :disabled="!data.ready" @click="beginSignOff">填写签认</el-button>
        <el-button @click="load">刷新检查</el-button>
      </div>
    </div>

    <el-dialog v-model="formVisible" title="投运签认" width="min(520px, 95vw)" append-to-body>
      <el-form label-width="100px" @submit.prevent="submit">
        <el-form-item label="验收类型" required>
          <el-radio-group v-model="form.mode">
            <el-radio value="simulation">模拟演练</el-radio>
            <el-radio value="field">现场验收</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="点表证据" required>
          <el-input v-model="form.pointsRef" maxlength="200" placeholder="例：点表版本与核对记录编号" />
        </el-form-item>
        <el-form-item label="计量及倍率" required>
          <el-input v-model="form.meteringRef" maxlength="200" placeholder="例：表码、倍率及现场对账记录" />
        </el-form-item>
        <el-form-item label="通知证据" required>
          <el-input v-model="form.notificationRef" maxlength="200" placeholder="例：接收方确认或演练记录编号" />
        </el-form-item>
        <el-form-item v-if="data?.pcsInScope" label="PCS 口径" required>
          <el-select v-model="form.pcsSemantics" placeholder="选择实际口径">
            <el-option value="incremental" label="逐次增量" />
            <el-option value="cumulative" label="累计表码" :disabled="form.mode === 'field'" />
            <el-option value="unknown" label="待核实" :disabled="form.mode === 'field'" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.mode === 'field'" label="现场核验">
          <el-checkbox v-model="attested">我已在现场核对设备、计量与通知收件证据</el-checkbox>
        </el-form-item>
        <el-form-item>
          <el-button native-type="submit" type="primary" :disabled="!formValid" :loading="saving">记录签认</el-button>
        </el-form-item>
      </el-form>
    </el-dialog>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '@/api/request'
import { useUserStore } from '@/stores/user'

interface ReadinessItem {
  key: string
  label: string
  status: 'ok' | 'todo' | 'warn'
  detail: string
  action: string | null
}

type Mode = 'simulation' | 'field'
type PcsSemantics = 'notApplicable' | 'incremental' | 'cumulative' | 'unknown'
interface SignOff {
  signedAt: string
  signedBy: number
  meterSampleAt: string
  pointsRef: string
  meteringRef: string
  notificationRef: string
  pcsSemantics: PcsSemantics
  matchesConfig: boolean
}

interface Readiness {
  siteId: number
  siteName: string
  ready: boolean
  items: ReadinessItem[]
  pcsInScope: boolean
  configFingerprint: string
  simulation?: SignOff
  field?: SignOff
}

const visible = defineModel<boolean>({ default: false })
const router = useRouter()
const userStore = useUserStore()
const pcsLabels: Record<PcsSemantics, string> = {
  notApplicable: '不适用', incremental: '逐次增量', cumulative: '累计表码', unknown: '待核实'
}

const STATUS_TEXT: Record<string, string> = { ok: '就绪', todo: '待补齐', warn: '建议' }
const STATUS_TYPE: Record<string, 'success' | 'danger' | 'warning'> = {
  ok: 'success',
  todo: 'danger',
  warn: 'warning'
}

/** 缺项对应的落地页（与各管理页路由一致） */
const ACTION_ROUTE: Record<string, string> = {
  wizard: '/asset/wizard',
  tariff: '/asset/tariff',
  devices: '/asset/devices',
  alertRules: '/alert/rules'
}

const data = ref<Readiness | null>(null)
const loading = ref(false)
const formVisible = ref(false)
const reviewed = ref<Readiness | null>(null)
const saving = ref(false)
const attested = ref(false)
const form = reactive({ mode: 'simulation' as Mode, pointsRef: '', meteringRef: '', notificationRef: '', pcsSemantics: '' as PcsSemantics | '' })
const records = computed(() => [
  { mode: 'simulation', label: '最近模拟演练', record: data.value?.simulation },
  { mode: 'field', label: '最近现场验收', record: data.value?.field }
])
const formValid = computed(() => Boolean(
  data.value?.ready && form.pointsRef.trim() && form.meteringRef.trim() && form.notificationRef.trim()
  && (!data.value.pcsInScope || (form.pcsSemantics && (form.mode === 'simulation' || form.pcsSemantics === 'incremental')))
  && (form.mode === 'simulation' || attested.value)
))
let siteId: number | null = null
let revision = 0

function open(site: { id: number }) {
  revision++
  siteId = site.id
  data.value = null
  formVisible.value = false
}

defineExpose({ open })

async function load() {
  if (siteId == null) return
  const current = ++revision
  loading.value = true
  try {
    const inspection = await request.get<unknown, Readiness>('/dashboard/site-readiness', { params: { siteId } })
    if (revision === current) data.value = inspection
  } catch {
    if (revision === current) data.value = null
  } finally {
    if (revision === current) loading.value = false
  }
}

function beginSignOff() {
  reviewed.value = data.value
  Object.assign(form, { mode: 'simulation', pointsRef: '', meteringRef: '', notificationRef: '', pcsSemantics: '' })
  attested.value = false
  formVisible.value = true
}

async function submit() {
  const inspection = reviewed.value
  if (!formValid.value || !inspection || saving.value) return
  saving.value = true
  const current = revision
  try {
    await request.post('/dashboard/site-readiness/signoffs', {
      ...form,
      configFingerprint: inspection.configFingerprint,
      pcsSemantics: inspection.pcsInScope ? form.pcsSemantics : 'notApplicable'
    }, { params: { siteId: inspection.siteId } })
    ElMessage.success('签认已记录')
    if (revision === current) {
      formVisible.value = false
      await load()
    }
  } catch {
    // The request handler shows the failure and the form keeps the evidence for review.
  } finally {
    saving.value = false
  }
}

function formatTime(value: string) {
  return new Date(value).toLocaleString('zh-CN')
}

function goAction(action: string) {
  const path = ACTION_ROUTE[action]
  if (!path) return
  visible.value = false
  void router.push(path)
}
</script>

<style scoped>
.signoffs {
  display: grid;
  gap: 16px;
  margin-top: 16px;
  overflow-wrap: anywhere;
}
</style>
