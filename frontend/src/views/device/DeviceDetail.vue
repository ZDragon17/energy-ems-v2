<template>
  <PageContainer>
    <template #title>{{ device?.name || '设备详情' }}</template>
    <template #description>实时状态、24 小时遥测与设备台账</template>
    <template #actions>
      <el-button @click="reload">刷新</el-button>
      <el-button v-if="device?.sn" @click="goDevices">返回设备列表</el-button>
    </template>

    <el-row v-if="loadError" :gutter="16">
      <el-col :span="24">
        <div class="dd-card">
          <el-empty :image-size="90" :description="`无法查看该设备：${loadError}`">
            <el-button type="primary" @click="goDevices">返回设备列表</el-button>
          </el-empty>
        </div>
      </el-col>
    </el-row>
    <el-row v-else :gutter="16">
      <el-col :span="14">
        <div class="dd-card">
          <div class="dd-card-title">台账信息</div>
          <el-descriptions v-loading="loading" :column="2" border>
            <el-descriptions-item label="ID">{{ device?.id ?? '--' }}</el-descriptions-item>
            <el-descriptions-item label="名称">{{ device?.name ?? '--' }}</el-descriptions-item>
            <el-descriptions-item label="SN">{{ device?.sn || '--' }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <StatusTag v-if="device" :value="device.status" />
              <span v-else>--</span>
            </el-descriptions-item>
            <el-descriptions-item label="所属站点">
              <el-button v-if="device?.siteId" link type="primary" @click="openSite(device.siteId)">{{ siteLabel }}</el-button>
              <span v-else>{{ siteLabel }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="产品">
              {{ productLabel || (device?.productId != null ? '#' + device.productId : '--') }}
            </el-descriptions-item>
            <el-descriptions-item label="通信协议">{{ device?.protocol || '--' }}</el-descriptions-item>
            <el-descriptions-item label="最后心跳">{{ fmtTime(device?.lastHeartbeat, true) }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{ fmtTime(device?.createTime, true) }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{ fmtTime(device?.updateTime, true) }}</el-descriptions-item>
          </el-descriptions>
        </div>
      </el-col>
      <el-col :span="10">
        <div class="dd-card">
          <div class="dd-card-title">
            实时状态（Redis）
            <el-button link type="primary" @click="loadState">刷新状态</el-button>
          </div>
          <el-table v-loading="stateLoading" :data="stateRows" size="small" border max-height="360">
            <el-table-column prop="key" label="指标" min-width="140" />
            <el-table-column prop="value" label="值" min-width="140" />
            <template #empty>
              <el-empty :image-size="60" description="设备暂无上报数据" />
            </template>
          </el-table>
        </div>
      </el-col>
    </el-row>

    <ChartCard v-if="device" class="dd-chart" title="24 小时遥测曲线" subtitle="按指标展示小时均值"
      :loading="telemetryLoading" :error="telemetryError" :empty="telemetrySeries.length === 0"
      :option="telemetryOption" height="280px" @retry="loadTelemetry" />
    <!-- 设备加载成功才挂工作台卡片：404 深链不产生子卡片 API 噪音（R98） -->
    <el-row v-if="device" :gutter="16" style="margin-top: 16px">
      <el-col :span="14">
        <DeviceLifecycleCard :device-id="deviceId" :device-name="device?.name" @scrapped="reload" />
      </el-col>
      <el-col :span="10">
        <DeviceKeysCard :device-id="deviceId" :device-name="device?.name" />
      </el-col>
    </el-row>

    <div v-if="isAdmin" class="dd-card" style="margin-top: 16px">
      <div class="dd-card-title">远程指令（管理员）</div>
      <el-form :inline="true" class="cmd-form">
        <el-form-item label="功能码" required>
          <el-input v-model="cmd.functionCode" placeholder="如 setChargeLimit / restart" style="width: 220px" />
        </el-form-item>
        <el-form-item label="参数">
          <el-input v-model="cmd.params" placeholder='JSON 字符串，如 {"limitKw":50}' style="width: 280px" />
        </el-form-item>
        <el-form-item>
          <el-button type="warning" :loading="sending" @click="onSend">下发指令</el-button>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="cmdResult"
        :title="cmdResult"
        :type="cmdOk ? 'success' : 'error'"
        :closable="false"
        show-icon
      />
      <!-- 命令执行结果查询（R67：V60 ACK 闭环读侧此前无 UI，「以命令日志为准」无兑现路径） -->
      <div v-if="lastCommandId" class="cmd-result-row">
        <el-button size="small" :loading="cmdQuerying" @click="refreshCommandResult">
          查询执行结果
        </el-button>
        <el-tag v-if="cmdStatus" :type="cmdStatus === 'success' ? 'success' : cmdStatus === 'pending' ? 'info' : 'danger'" size="small">
          {{ CMD_RESULT_LABEL[cmdStatus] ?? cmdStatus }}
        </el-tag>
        <span v-if="cmdStatusDetail" class="cmd-detail">{{ cmdStatusDetail }}</span>
      </div>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import StatusTag from '@/components/StatusTag.vue'
import DeviceLifecycleCard from '@/components/device/DeviceLifecycleCard.vue'
import { lineChartBase } from '@/utils/chartTheme'
import { getDeviceTelemetry, type DeviceTelemetryHistory } from '@/api/deviceDetail'
import ChartCard from '@/components/ChartCard.vue'
import { fmtTime } from '@/utils/format'
import { getDevice, getDeviceState, sendDeviceCommand, getCommandResult, type DeviceInstance } from '@/api/deviceDetail'
import { listProducts, type ProductTemplate } from '@/api/product'
import { listSites, type Site } from '@/api/site'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const deviceId = ref(route.params.id as string)
const device = ref<DeviceInstance | null>(null)
/** 加载失败（403 无站点权限 / 404 不存在）：显示明确错误态而非 "--" 空壳（R23 实测） */
const loadError = ref('')
const sites = ref<Site[]>([])
const loading = ref(false)

const stateLoading = ref(false)
const stateRows = ref<{ key: string; value: string }[]>([])

const cmd = reactive({ functionCode: '', params: '' })
const sending = ref(false)
const cmdResult = ref('')
const cmdOk = ref(false)
/** 最近一次下发的命令日志 ID（查询执行结果用，R67） */
const lastCommandId = ref<number | null>(null)
const cmdQuerying = ref(false)
const cmdStatus = ref('')
const cmdStatusDetail = ref('')
const CMD_RESULT_LABEL: Record<string, string> = {
  pending: '等待设备确认',
  success: '执行成功',
  failed: '执行失败'
}

onMounted(() => {
  reload()
  listSites({ pageNum: 1, pageSize: 200 })
    .then((res) => {
      sites.value = (res.records ?? res.list ?? []) as Site[]
    })
    .catch(() => { /* 站点名降级 #id */ })
  // 产品字典（V65）：产品名展示用，失败降级 #productId
  listProducts()
    .then((all) => { products.value = all || [] })
    .catch(() => { /* 降级 #id */ })
})

// deviceId 变化时自动刷新（路由复用场景）
watch(deviceId, () => {
  void reload()
})

// 也监听 route.params.id 变化同步到 deviceId ref
watch(() => route.params.id, (newId) => {
  deviceId.value = newId as string
})

const siteLabel = computed(() => {
  const siteId = device.value?.siteId
  if (siteId == null) return '--'
  return sites.value.find((s) => s.id === siteId)?.name ?? `#${siteId}`
})

/** 产品维度展示（V65）：productId 反查产品字典 → 厂商 · 名称 / 型号；字典失败退回 #id */
const products = ref<ProductTemplate[]>([])
const productLabel = computed(() => {
  const pid = device.value?.productId
  if (pid == null) return ''
  const p = products.value.find((x) => x.id === pid)
  if (!p) return ''
  return `${p.manufacturer ? p.manufacturer + ' · ' : ''}${p.name}${p.model ? ' / ' + p.model : ''}`
})

async function reload() {
  loading.value = true
  loadError.value = ''
  device.value = null
  try {
    device.value = await getDevice(deviceId.value)
  } catch (e) {
    // 403/404：拦截器已 toast；页面就地给明确错误态替代 "--" 空壳。
    // 设备不存在时不再继续打实时状态查询（对 404 设备的每 30s 轮询只会刷屏 console）
    loading.value = false
    return
  } finally {
    loading.value = false
  }
  void loadState()
  void loadTelemetry()
}

async function loadState() {
  // 设备加载失败（404/403，见 loadError）时不再查询实时状态——对不存在设备的
  // 每次轮询只会产生 console 噪音（R98 深链走查）
  if (loadError.value || !device.value) {
    stateRows.value = []
    return
  }
  stateLoading.value = true
  try {
    // 后端返回 Redis 键值 Map：统一转字符串展示
    const raw = (await getDeviceState(deviceId.value)) || {}
    stateRows.value = Object.entries(raw).map(([key, value]) => ({ key: METRIC_LABELS[key] ?? key, value: String(value) }))
  } finally {
    stateLoading.value = false
  }
}

async function onSend() {
  // 前端拦截（功能码缺失/参数非法 JSON）时先清掉上次下发的结果条，
  // 避免旧成功结果被误读为本次结果（R97，同 R94 旧数据残留模式）；命令日志查询行保留（上次指令真实存在）
  cmdResult.value = ''
  cmdOk.value = false
  if (!cmd.functionCode) {
    ElMessage.warning('请填写功能码')
    return
  }
  if (cmd.params) {
    try {
      JSON.parse(cmd.params)
    } catch {
      ElMessage.warning('参数必须是合法 JSON 字符串')
      return
    }
  }
  await ElMessageBox.confirm(
    `确认向设备「${device.value?.name ?? deviceId.value}」下发指令「${cmd.functionCode}」？设备离线时指令会失败。`,
    '二次确认',
    { type: 'warning' }
  )
  sending.value = true
  cmdResult.value = ''
  lastCommandId.value = null
  cmdStatus.value = ''
  cmdStatusDetail.value = ''
  try {
    const logId = await sendDeviceCommand(deviceId.value, { functionCode: cmd.functionCode, params: cmd.params || undefined })
    cmdOk.value = true
    lastCommandId.value = logId
    cmdResult.value = `指令已受理，命令日志 ID：${logId}`
  } catch (e) {
    // 设备离线等失败场景如实展示后端错误信息（拦截器已 toast，这里留痕到面板）
    cmdOk.value = false
    cmdResult.value = `指令下发失败：${e instanceof Error ? e.message : '未知错误'}`
  } finally {
    sending.value = false
  }
}

/** 查询命令执行结果（V60 ACK 闭环：pending→success/failed；超时由后端扫描置 failed(ACK_TIMEOUT)） */
async function refreshCommandResult() {
  if (!lastCommandId.value) return
  cmdQuerying.value = true
  try {
    const r = await getCommandResult(deviceId.value, lastCommandId.value)
    cmdStatus.value = r.result || ''
    const parts: string[] = []
    if (r.ackTime) parts.push(`设备确认于 ${fmtTime(r.ackTime, true)}`)
    if (r.errorCode) parts.push(`错误码 ${r.errorCode}`)
    if (r.errorMessage) parts.push(r.errorMessage)
    cmdStatusDetail.value = parts.join(' · ')
  } catch {
    cmdStatus.value = ''
    cmdStatusDetail.value = ''
  } finally {
    cmdQuerying.value = false
  }
}

function goDevices() {
  const siteId = route.query.siteId
  router.push({ path: '/asset/devices', query: typeof siteId === 'string' ? { siteId } : undefined })
}

function openSite(id: number) {
  void router.push(`/sites/${id}`)
}

const METRIC_LABELS: Record<string, string> = {
  activePower: '有功功率 (kW)', reactivePower: '无功功率 (kvar)', soc: '电池 SOC (%)',
  temperature: '温度 (°C)', voltage: '电压 (V)', current: '电流 (A)',
  pvPower: '光伏功率 (kW)', loadPower: '负荷功率 (kW)'
}
const telemetry = ref<DeviceTelemetryHistory | null>(null)
const telemetryLoading = ref(false)
const telemetryError = ref('')
const telemetrySeries = computed(() => telemetry.value?.series.filter((s) => s.points.length > 0) ?? [])
const telemetryOption = computed(() => {
  const times = telemetrySeries.value[0]?.points.map((p) => p.time) ?? []
  return lineChartBase(times, telemetrySeries.value.map((s) => ({
    name: METRIC_LABELS[s.metric] ?? s.metric,
    type: 'line' as const,
    showSymbol: false,
    data: s.points.map((p) => p.avg)
  })))
})

async function loadTelemetry() {
  if (loadError.value || !device.value) return
  telemetryLoading.value = true
  telemetryError.value = ''
  try {
    telemetry.value = await getDeviceTelemetry(deviceId.value, 24)
  } catch (e) {
    telemetry.value = null
    telemetryError.value = e instanceof Error ? e.message : '遥测加载失败'
  } finally {
    telemetryLoading.value = false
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
.cmd-form {
  margin-bottom: 12px;
}
.dd-chart { margin-top: 16px; }
</style>
