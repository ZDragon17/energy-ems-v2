<template>
  <div class="dd-card">
    <div class="dd-card-title">
      生命周期与资产档案
      <span class="head-actions">
        <el-button size="small" link type="primary" @click="reload">刷新</el-button>
        <el-button v-if="isAdmin" size="small" link type="primary" @click="openAdd">登记档案</el-button>
        <el-button v-if="isAdmin && !scrapped" size="small" link type="danger" @click="openScrap">报废</el-button>
      </span>
    </div>

    <el-alert
      v-if="scrapped"
      title="该设备已报废（终态）：策略下发与数据上报均已停止"
      type="warning"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
    />

    <el-tabs v-model="tab">
      <el-tab-pane :label="`资产档案 (${assets.length})`" name="assets">
        <el-table v-loading="loading" :data="assets" size="small" border max-height="320">
          <el-table-column prop="recordType" label="类型" width="90">
            <template #default="{ row }">{{ recordLabel(row.recordType) }}</template>
          </el-table-column>
          <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
          <el-table-column prop="operator" label="经办人" width="110" />
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.recordTime ?? row.createTime, true) }}</template>
          </el-table-column>
          <template #empty>
            <el-empty :image-size="60" description="暂无档案记录" />
          </template>
        </el-table>
      </el-tab-pane>
      <el-tab-pane :label="`系统事件 (${events.length})`" name="events">
        <el-table v-loading="loading" :data="events" size="small" border max-height="320">
          <el-table-column prop="eventType" label="事件" width="110">
            <template #default="{ row }">{{ EVENT_TYPE_LABELS[row.eventType] ?? row.eventType }}</template>
          </el-table-column>
          <el-table-column prop="detail" label="详情" min-width="220" show-overflow-tooltip />
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.createTime, true) }}</template>
          </el-table-column>
          <template #empty>
            <el-empty :image-size="60" description="暂无系统事件" />
          </template>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 登记档案 -->
    <el-dialog v-model="addVisible" title="登记资产档案" width="440px" append-to-body>
      <el-form :model="addForm" label-width="80px">
        <el-form-item label="类型" required>
          <el-select v-model="addForm.recordType" style="width: 160px">
            <el-option v-for="t in RECORD_TYPES" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="内容" required>
          <el-input v-model="addForm.content" type="textarea" :rows="3" placeholder="如：更换风扇模组，供应商 XX" />
        </el-form-item>
        <el-form-item label="经办人">
          <el-input v-model="addForm.operator" placeholder="留空记当前登录账号" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onAdd">保存</el-button>
      </template>
    </el-dialog>

    <!-- 报废（终态不可逆，双重确认） -->
    <el-dialog v-model="scrapVisible" title="设备报废" width="440px" append-to-body>
      <el-alert
        type="error"
        :closable="false"
        show-icon
        title="报废为终态操作，不可恢复"
        description="报废后设备停用、密钥吊销、不再参与遥测与计费；历史数据保留。"
        style="margin-bottom: 12px"
      />
      <el-form :model="scrapForm" label-width="80px">
        <el-form-item label="原因" required>
          <el-input v-model="scrapForm.reason" type="textarea" :rows="2" placeholder="如：电池衰减超限，返厂" />
        </el-form-item>
        <el-form-item label="经办人">
          <el-input v-model="scrapForm.operator" placeholder="留空记当前登录账号" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="scrapVisible = false">取消</el-button>
        <el-button type="danger" :loading="scrapping" @click="onScrap">确认报废</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { fmtTime } from '@/utils/format'
import {
  listAssetRecords,
  listLifecycleEvents,
  addAssetRecord,
  scrapDevice,
  RECORD_TYPES,
  EVENT_TYPE_LABELS,
  type AssetRecord,
  type LifecycleEvent
} from '@/api/deviceLifecycle'
import { useUserStore } from '@/stores/user'

const props = defineProps<{ deviceId: string | number; deviceName?: string }>()
const emit = defineEmits<{ scrapped: [] }>()

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const tab = ref('assets')
const loading = ref(false)
const assets = ref<AssetRecord[]>([])
const events = ref<LifecycleEvent[]>([])

// 事件流含 scrap 即视为已报废（终态）
const scrapped = computed(() => events.value.some((e) => e.eventType === 'scrap'))

async function reload() {
  loading.value = true
  try {
    const [a, e] = await Promise.all([
      listAssetRecords(props.deviceId),
      listLifecycleEvents(props.deviceId)
    ])
    assets.value = a ?? []
    events.value = e ?? []
  } catch {
    // 设备不存在（404，深链敲错 id 等）：就地空态，不产生 unhandled rejection 噪音（R98）
    assets.value = []
    events.value = []
  } finally {
    loading.value = false
  }
}

onMounted(reload)

// deviceId 变化时自动刷新（路由复用场景）
watch(() => props.deviceId, () => void reload())

// ---- 登记档案 ----
const addVisible = ref(false)
const saving = ref(false)
const addForm = reactive({ recordType: 'maintain', content: '', operator: '' })

/** 后端 recordType 为英文常量，档案列表转中文展示 */
function recordLabel(type: string): string {
  return RECORD_TYPES.find((t) => t.value === type)?.label ?? type
}

function openAdd() {
  Object.assign(addForm, { recordType: 'maintain', content: '', operator: '' })
  addVisible.value = true
}

async function onAdd() {
  if (!addForm.content.trim()) {
    ElMessage.warning('请填写档案内容')
    return
  }
  saving.value = true
  try {
    await addAssetRecord(props.deviceId, {
      recordType: addForm.recordType,
      content: addForm.content.trim(),
      operator: addForm.operator.trim() || undefined
    })
    ElMessage.success('档案已登记')
    addVisible.value = false
    await reload()
  } finally {
    saving.value = false
  }
}

// ---- 报废 ----
const scrapVisible = ref(false)
const scrapping = ref(false)
const scrapForm = reactive({ reason: '', operator: '' })

function openScrap() {
  Object.assign(scrapForm, { reason: '', operator: '' })
  scrapVisible.value = true
}

async function onScrap() {
  if (!scrapForm.reason.trim()) {
    ElMessage.warning('请填写报废原因')
    return
  }
  await ElMessageBox.confirm(
    `再次确认：报废设备「${props.deviceName ?? props.deviceId}」不可恢复，是否继续？`,
    '最终确认',
    { type: 'error', confirmButtonText: '报废', cancelButtonText: '取消' }
  )
  scrapping.value = true
  try {
    await scrapDevice(props.deviceId, {
      reason: scrapForm.reason.trim(),
      operator: scrapForm.operator.trim() || undefined
    })
    ElMessage.success('设备已报废')
    scrapVisible.value = false
    emit('scrapped')
    await reload()
  } finally {
    scrapping.value = false
  }
}
</script>

<style scoped>
.dd-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px;
}
.dd-card-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 12px;
}
.head-actions {
  display: inline-flex;
  gap: 4px;
}
</style>
