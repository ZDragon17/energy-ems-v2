<template>
  <PageContainer>
    <template #title>{{ site?.name || '站点详情' }}</template>
    <template #description>站点档案、设备运行、告警与账单，从一处继续。</template>
    <template #actions>
      <el-button @click="router.push('/asset/sites')">返回站点列表</el-button>
      <el-button v-if="site" @click="readinessVisible = true">就绪度检查</el-button>
    </template>

    <el-alert v-if="loadError" type="error" :closable="false" show-icon class="state-alert"
      :title="`站点信息加载失败：${loadError}`" description="可重试，或返回站点列表重新进入。">
      <template #default>
        <el-button size="small" type="primary" @click="reload">重试</el-button>
        <el-button size="small" @click="router.push('/asset/sites')">返回站点列表</el-button>
      </template>
    </el-alert>

    <template v-else-if="site">
      <div class="kpi-row">
        <StatCard label="接入设备" :value="devices.length" suffix="台" icon="Cpu" :loading="dataLoading">
          <template #extra><el-button link type="primary" @click="tab = 'devices'">查看台账</el-button></template>
        </StatCard>
        <StatCard label="活动告警" :value="activeAlerts.length" suffix="条" icon="Bell" tone="danger" :loading="dataLoading">
          <template #extra><el-button link type="primary" @click="tab = 'alerts'">查看告警</el-button></template>
        </StatCard>
        <StatCard label="装机容量" :value="site.capacityKw ?? '—'" suffix="kW" icon="Odometer" />
        <StatCard label="变压器容量" :value="site.transformerKva ?? '—'" suffix="kVA" icon="Connection" />
      </div>

      <el-card class="detail-card" shadow="never">
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="站点编号">{{ site.id }}</el-descriptions-item>
          <el-descriptions-item label="站点类型">{{ typeLabel(site.type) }}</el-descriptions-item>
          <el-descriptions-item label="运行状态"><StatusTag :value="String(site.status ?? '')" /></el-descriptions-item>
          <el-descriptions-item label="地址" :span="2">{{ site.address || '未填写' }}</el-descriptions-item>
          <el-descriptions-item label="租户编号">{{ site.tenantId ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="光伏装机">{{ site.pvCapacityKw ?? '未配置' }} kW</el-descriptions-item>
          <el-descriptions-item label="储能功率">{{ site.storagePowerKw ?? '未配置' }} kW</el-descriptions-item>
        </el-descriptions>
        <div class="next-step">
          <span class="next-label">下一步</span>
          <el-button link type="primary" @click="tab = 'overview'">看运行曲线</el-button>
          <el-button link type="primary" @click="tab = 'devices'">查设备</el-button>
          <el-button link type="primary" @click="router.push({ path: '/billing/monthly', query: { siteId: String(site.id) } })">看账单</el-button>
        </div>
      </el-card>

      <el-tabs v-model="tab" class="detail-tabs">
        <el-tab-pane label="运行曲线" name="overview">
          <ChartCard title="设备遥测趋势" subtitle="选择设备查看近 24 小时实测值"
            :loading="telemetryLoading" :error="telemetryError" :empty="series.length === 0"
            :option="chartOption" height="300px" @retry="loadTelemetry">
            <template #empty>
              <el-empty :image-size="72" description="该设备暂无遥测数据，可先检查设备是否在线" />
            </template>
            <template #extra>
              <el-select v-model="selectedDevice" placeholder="选择设备" size="small" style="width: 200px"
                @change="loadTelemetry">
                <el-option v-for="d in devices" :key="d.id" :label="d.name" :value="d.id" />
              </el-select>
            </template>
          </ChartCard>
          <div v-if="selectedDevice" class="next-step">
            <el-button link type="primary" @click="openDevice(selectedDevice)">查看设备详情与实时状态</el-button>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`设备（${devices.length}）`" name="devices">
          <el-table :data="devices" size="small" border v-loading="dataLoading">
            <el-table-column prop="name" label="设备名称" min-width="180">
              <template #default="{ row }">
                <el-button link type="primary" @click="openDevice(row.id)">{{ row.name }}</el-button>
              </template>
            </el-table-column>
            <el-table-column prop="sn" label="序列号" min-width="180" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template #default="{ row }"><StatusTag :value="row.status" /></template>
            </el-table-column>
            <el-table-column label="操作" width="120" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openDevice(row.id)">查看详情</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty :image-size="72" description="该站点还没有设备">
                <el-button type="primary" @click="router.push('/asset/wizard')">接入设备</el-button>
              </el-empty>
            </template>
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="`告警（${activeAlerts.length} 条活动）`" name="alerts">
          <el-table :data="activeAlerts" size="small" border v-loading="dataLoading">
            <el-table-column label="级别" width="90">
              <template #default="{ row }"><StatusTag :value="row.level" /></template>
            </el-table-column>
            <el-table-column prop="message" label="告警内容" min-width="260" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template #default="{ row }"><StatusTag :value="row.status" /></template>
            </el-table-column>
            <el-table-column prop="occurTime" label="发生时间" width="170" />
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openAlert(row.id)">处理告警</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty :image-size="72" description="该站点当前没有活动告警，运行正常" />
            </template>
          </el-table>
          <div class="next-step">
            <el-button link type="primary" @click="router.push({ path: '/alert/center', query: { siteId: String(site.id) } })">查看全部告警记录</el-button>
          </div>
        </el-tab-pane>

        <el-tab-pane label="账单与月结" name="billing">
          <el-table :data="bills" size="small" border v-loading="dataLoading">
            <el-table-column prop="billMonth" label="账期" width="120" />
            <el-table-column prop="kwh" label="用电量（kWh）" width="140" />
            <el-table-column prop="totalFee" label="账单金额（元）" width="150" />
            <el-table-column label="状态" width="110">
              <template #default="{ row }"><StatusTag :value="row.status" /></template>
            </el-table-column>
            <template #empty>
              <el-empty :image-size="72" description="该站点本年还没有月账单">
                <el-button type="primary" @click="openBilling">前往账单与月结</el-button>
              </el-empty>
            </template>
          </el-table>
          <div class="next-step">
            <el-button link type="primary" @click="openBilling">查看账单、收款与月结</el-button>
          </div>
        </el-tab-pane>
      </el-tabs>

      <SiteReadinessDrawer v-if="site" v-model="readinessVisible" :site-id="site.id" />
    </template>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { EChartsOption } from 'echarts'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusTag from '@/components/StatusTag.vue'
import SiteReadinessDrawer from '@/components/site/SiteReadinessDrawer.vue'
import { getSite, type Site } from '@/api/site'
import { listDevices, type Device } from '@/api/device'
import { listAlerts, type AlertItem } from '@/api/alert'
import { listMonthlyBills, type BillMonthly } from '@/api/billingAdmin'
import { getDeviceTelemetry, type DeviceTelemetryHistory } from '@/api/deviceDetail'
import { usePageData } from '@/composables/usePageData'
import { lineChartBase } from '@/utils/chartTheme'

const route = useRoute()
const router = useRouter()
const siteId = computed(() => Number(route.params.id))

const { data: site, error: loadError, reload } = usePageData<Site>(() => getSite(siteId.value))
const devices = ref<Device[]>([])
const alerts = ref<AlertItem[]>([])
const bills = ref<BillMonthly[]>([])
const dataLoading = ref(false)
const dataError = ref('')
const tab = ref('overview')
const readinessVisible = ref(false)
const selectedDevice = ref<number | undefined>(undefined)
const telemetry = ref<DeviceTelemetryHistory | null>(null)
const telemetryLoading = ref(false)
const telemetryError = ref('')

const activeAlerts = computed(() => alerts.value.filter((a) => a.status === 'active'))
const METRIC_LABELS: Record<string, string> = {
  activePower: '有功功率 (kW)', reactivePower: '无功功率 (kvar)', soc: '电池 SOC (%)',
  temperature: '温度 (°C)', voltage: '电压 (V)', current: '电流 (A)',
  pvPower: '光伏功率 (kW)', loadPower: '负荷功率 (kW)'
}
const series = computed(() => (telemetry.value?.series ?? []).filter((s) => s.points.length > 0))

const chartOption = computed<EChartsOption>(() => {
  const times = series.value[0]?.points.map((p) => p.time) ?? []
  return lineChartBase(times, series.value.map((s) => ({
    name: METRIC_LABELS[s.metric] ?? s.metric,
    type: 'line' as const,
    smooth: true,
    showSymbol: false,
    data: s.points.map((p) => p.avg)
  })))
})

function typeLabel(type?: string) {
  return { factory: '工商业储能', evcs: '光储充站点', home: '家庭储能' }[type ?? ''] ?? '通用站点'
}

function openDevice(id: number) {
  void router.push({ path: `/devices/${id}`, query: { siteId: String(siteId.value) } })
}

function openAlert(id: number) {
  void router.push({ path: '/alert/center', query: { alertId: String(id) } })
}

function openBilling() {
  void router.push({ path: '/billing/monthly', query: { siteId: String(siteId.value) } })
}

async function loadSiteData() {
  dataLoading.value = true
  dataError.value = ''
  try {
    const [deviceRows, alertRows, billRows] = await Promise.all([
      listDevices({ siteId: siteId.value }),
      listAlerts({ siteId: siteId.value, page: 1, pageSize: 50, status: 'active' }),
      listMonthlyBills({ siteId: siteId.value, year: new Date().getFullYear() })
    ])
    devices.value = Array.isArray(deviceRows) ? deviceRows : deviceRows.records ?? []
    alerts.value = alertRows.records ?? alertRows.list ?? []
    bills.value = billRows ?? []
    if (selectedDevice.value == null && devices.value.length) selectedDevice.value = devices.value[0].id
    if (devices.value.length) await loadTelemetry()
  } catch (e) {
    dataError.value = e instanceof Error ? e.message : '站点关联数据加载失败'
    ElMessage.error(dataError.value)
  } finally {
    dataLoading.value = false
  }
}

async function loadTelemetry() {
  if (selectedDevice.value == null) return
  telemetryLoading.value = true
  telemetryError.value = ''
  try {
    telemetry.value = await getDeviceTelemetry(selectedDevice.value, 24)
  } catch (e) {
    telemetry.value = null
    telemetryError.value = e instanceof Error ? e.message : '遥测数据加载失败'
  } finally {
    telemetryLoading.value = false
  }
}

watch(siteId, () => { void loadSiteData() }, { immediate: true })
</script>

<style scoped>
.state-alert { margin-bottom: 16px; }
.kpi-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); gap: 16px; margin-bottom: 16px; }
.detail-card { margin-bottom: 16px; }
.detail-tabs :deep(.el-tabs__content) { padding-top: 16px; }
.next-step { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; margin-top: 14px; }
.next-label { font-size: 12px; color: var(--text-muted); }
</style>
