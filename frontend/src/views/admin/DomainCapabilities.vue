<template>
  <PageContainer>
    <template #title>领域能力引擎</template>
    <template #description>市场清算、总账、OTA、数据质量、多能源、AI 与外部系统的可计算能力</template>

    <div class="toolbar">
      <span class="toolbar-label">站点</span>
      <el-input-number v-model="siteId" :min="1" controls-position="right" aria-label="站点ID" />
    </div>

    <el-tabs v-model="tab">
      <el-tab-pane label="市场清算" name="market">
        <el-form :model="market" label-width="120px" class="form">
          <el-form-item label="周期"><el-input v-model="market.period" placeholder="2026-11" /></el-form-item>
          <el-form-item label="市场"><el-input v-model="market.market" /></el-form-item>
          <el-form-item label="品种"><el-input v-model="market.product" /></el-form-item>
          <el-form-item label="基线口径">
            <el-select v-model="market.baselineMethod">
              <el-option label="简单平均" value="simple_average" />
              <el-option label="最高 X 个均值" value="high_x_of_x" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="market.baselineMethod === 'high_x_of_x'" label="X 值">
            <el-input-number v-model="market.highX" :min="1" />
          </el-form-item>
          <el-form-item label="基线样本"><el-input v-model="market.samples" placeholder="100,120,90,110,80,95" /></el-form-item>
          <el-form-item label="计划电量"><el-input-number v-model="market.scheduledKwh" /></el-form-item>
          <el-form-item label="实测电量"><el-input-number v-model="market.measuredKwh" /></el-form-item>
          <el-form-item label="考核死区"><el-input-number v-model="market.deadbandKwh" /></el-form-item>
          <el-form-item label="惩罚系数"><el-input-number v-model="market.penaltyCoefficient" :step="0.1" /></el-form-item>
          <el-form-item><el-button type="primary" :loading="busy" @click="runMarket">执行清算</el-button></el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="总账" name="finance">
        <el-form :model="finance" label-width="120px" class="form">
          <el-form-item label="账期"><el-input v-model="finance.period" placeholder="2026-11" /></el-form-item>
          <el-form-item label="分录 JSON">
            <el-input v-model="finance.lines" type="textarea" :rows="4" />
          </el-form-item>
          <el-form-item label="冲销凭证号"><el-input v-model="finance.entryNo" placeholder="GL-2026-11-000001" /></el-form-item>
          <el-form-item label="冲销原因"><el-input v-model="finance.reason" /></el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="runPosting">过账</el-button>
            <el-button :loading="busy" @click="runOpenPeriod">开启账期</el-button>
            <el-button :loading="busy" @click="runClosePeriod">封账</el-button>
            <el-button :loading="busy" @click="runEntries">查看分录</el-button>
            <el-button :loading="busy" @click="runReversal">红字冲销</el-button>
          </el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="OTA 下载" name="ota">
        <el-form :model="ota" label-width="120px" class="form">
          <el-form-item label="设备 SN"><el-input v-model="ota.sn" /></el-form-item>
          <el-form-item label="固件编码"><el-input v-model="ota.firmwareCode" /></el-form-item>
          <el-form-item label="版本"><el-input v-model="ota.version" /></el-form-item>
          <el-form-item label="固件大小"><el-input-number v-model="ota.totalSize" /></el-form-item>
          <el-form-item label="分片大小"><el-input-number v-model="ota.chunkSize" /></el-form-item>
          <el-form-item label="sha256">
            <el-input v-model="ota.checksumSha256" placeholder="64 位十六进制（固件哈希）" maxlength="64" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="runOtaPlan">建立下载计划</el-button>
            <el-button :loading="busy" @click="runOtaList">查询会话</el-button>
          </el-form-item>
          <el-form-item label="会话 ID"><el-input-number v-model="ota.sessionId" :min="1" /></el-form-item>
          <el-form-item label="分片偏移"><el-input-number v-model="ota.offset" :min="0" /></el-form-item>
          <el-form-item label="分片长度"><el-input-number v-model="ota.length" :min="1" /></el-form-item>
          <el-form-item label="计算哈希">
            <el-input v-model="ota.computedSha256" placeholder="设备侧计算出的 64 位 sha256" maxlength="64" />
          </el-form-item>
          <el-form-item>
            <el-button :loading="busy" @click="runOtaChunk">接收分片</el-button>
            <el-button :loading="busy" @click="runOtaResume">续传位置</el-button>
            <el-button :loading="busy" @click="runOtaVerify">校验固件</el-button>
            <el-button :loading="busy" @click="runOtaComplete">标记完成</el-button>
            <el-button :loading="busy" @click="runOtaRollback">健康回滚判定</el-button>
          </el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="数据质量" name="quality">
        <el-form :model="quality" label-width="120px" class="form">
          <el-form-item label="指标"><el-input v-model="quality.metric" /></el-form-item>
          <el-form-item label="检测类型">
            <el-select v-model="quality.kind">
              <el-option label="异常检测" value="anomaly" />
              <el-option label="漂移检测" value="drift" />
              <el-option label="完整度" value="completeness" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="quality.kind === 'drift'" label="基线均值">
            <el-input-number v-model="quality.baselineMean" />
          </el-form-item>
          <el-form-item v-if="quality.kind === 'drift'" label="当前均值">
            <el-input-number v-model="quality.currentMean" />
          </el-form-item>
          <el-form-item label="样本序列"><el-input v-model="quality.history" placeholder="100,102,98,101,99,100" /></el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="runQualityDetect">执行检测</el-button>
            <el-button :loading="busy" @click="runQualityList">未处置列表</el-button>
          </el-form-item>
          <el-form-item label="发现项 ID"><el-input-number v-model="quality.findingId" :min="1" /></el-form-item>
          <el-form-item label="处置说明"><el-input v-model="quality.resolution" /></el-form-item>
          <el-form-item>
            <el-button :loading="busy" @click="runQualityResolve">标记已处置</el-button>
            <el-button :loading="busy" @click="runQualityIgnore">标记忽略</el-button>
          </el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="多能源" name="energy">
        <el-form :model="energy" label-width="120px" class="form">
          <el-form-item label="介质">
            <el-select v-model="energy.medium">
              <el-option label="蒸汽" value="steam" />
              <el-option label="热水" value="hot_water" />
            </el-select>
          </el-form-item>
          <el-form-item label="温度 ℃"><el-input-number v-model="energy.temperatureC" /></el-form-item>
          <el-form-item label="压力 MPa"><el-input-number v-model="energy.pressureMpa" :step="0.1" /></el-form-item>
          <el-form-item label="输入能量"><el-input-number v-model="energy.inputEnergy" /></el-form-item>
          <el-form-item label="管网损耗 %"><el-input-number v-model="energy.lossPct" /></el-form-item>
          <el-form-item label="设备效率"><el-input-number v-model="energy.efficiency" :step="0.01" /></el-form-item>
          <el-form-item label="平衡输入"><el-input v-model="energy.inputs" placeholder='{"grid":1000}' /></el-form-item>
          <el-form-item label="平衡输出"><el-input v-model="energy.outputs" placeholder='{"load":980}' /></el-form-item>
          <el-form-item><el-button type="primary" :loading="busy" @click="runEnergy">计算</el-button></el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="AI 平台" name="ai">
        <el-form :model="ai" label-width="120px" class="form">
          <el-form-item label="特征集"><el-input v-model="ai.featureCode" /></el-form-item>
          <el-form-item label="当前状态"><el-input v-model="ai.currentState" /></el-form-item>
          <el-form-item label="事件">
            <el-select v-model="ai.event">
              <el-option label="running" value="running" />
              <el-option label="succeeded" value="succeeded" />
              <el-option label="failed" value="failed" />
            </el-select>
          </el-form-item>
          <el-form-item label="实验主体"><el-input v-model="ai.subjectId" /></el-form-item>
          <el-form-item label="变体"><el-input v-model="ai.variants" placeholder="A,B" /></el-form-item>
          <el-form-item label="期望分布"><el-input v-model="ai.expected" placeholder='{"low":0.5,"high":0.5}' /></el-form-item>
          <el-form-item label="实际分布"><el-input v-model="ai.actual" placeholder='{"low":0.95,"high":0.05}' /></el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="runTraining">推进训练</el-button>
            <el-button :loading="busy" @click="runExperiment">实验分流</el-button>
            <el-button :loading="busy" @click="runDrift">漂移监控</el-button>
            <el-button :loading="busy" @click="runFeatureVersion">特征版本</el-button>
          </el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="外部系统" name="integration">
        <el-form :model="integration" label-width="120px" class="form">
          <el-form-item label="系统标识"><el-input v-model="integration.systemCode" placeholder="erp" /></el-form-item>
          <el-form-item label="资源"><el-input v-model="integration.resource" /></el-form-item>
          <el-form-item label="幂等键"><el-input v-model="integration.idempotencyKey" /></el-form-item>
          <el-form-item label="载荷"><el-input v-model="integration.payload" type="textarea" :rows="3" /></el-form-item>
          <el-form-item label="间隔秒"><el-input-number v-model="integration.intervalSeconds" /></el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="runSyncCreate">创建同步作业</el-button>
            <el-button :loading="busy" @click="runSyncList">作业列表</el-button>
          </el-form-item>
          <el-form-item label="作业 ID"><el-input-number v-model="integration.jobId" :min="1" /></el-form-item>
          <el-form-item>
            <el-button :loading="busy" @click="runSyncComplete">标记同步成功</el-button>
          </el-form-item>
          <el-form-item label="回调签名"><el-input v-model="integration.signature" placeholder="HMAC-SHA256 hex" /></el-form-item>
          <el-form-item>
            <el-button :loading="busy" @click="runSyncCallback">回调验签</el-button>
          </el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>

      <el-tab-pane label="下发门禁" name="control">
        <p>依据设备与站点的配置值判定普通命令是否可下发。设备安全由现场保护系统负责。</p>
        <el-form label-width="120px" class="form">
          <el-form-item label="设备 ID"><el-input-number v-model="deviceId" :min="1" /></el-form-item>
          <el-form-item><el-button type="primary" :loading="busy" @click="runInterlock">检查下发条件</el-button></el-form-item>
        </el-form>
        <pre class="result">{{ result }}</pre>
      </el-tab-pane>
    </el-tabs>
  </PageContainer>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import {
  clearMarket,
  closeGlPeriod,
  computeEnergyBalance,
  createSyncJob,
  detectDataQuality,
  assignExperiment,
  listDataQualityFindings,
  listGlEntries,
  listOtaSessions,
  listSyncJobs,
  monitorModelDrift,
  openGlPeriod,
  planOtaSession,
  postGlEntry,
  transitionTraining,
  checkInterlock,
  acceptOtaChunk,
  verifyOtaSession,
  completeOtaSession,
  rollbackOtaSession,
  getOtaResumeOffset,
  reverseGlEntry,
  resolveDataQualityFinding,
  nextFeatureVersion,
  completeSyncJob,
  verifyIntegrationCallback
} from '@/api/enterprise'

const tab = ref('market')
const busy = ref(false)
const siteId = ref(1)
const deviceId = ref<number | undefined>(undefined)
const result = ref('')

const market = reactive({
  period: '2026-11',
  market: 'ISO',
  product: 'frequency',
  baselineMethod: 'simple_average',
  highX: 2,
  samples: '100,120,90,110,80,95',
  scheduledKwh: 100,
  measuredKwh: 130,
  deadbandKwh: 20,
  penaltyCoefficient: 0.5
})

const finance = reactive({
  period: '2026-11',
  entryNo: '',
  reason: '红字冲销',
  lines: '[{"accountCode":"1001","direction":"debit","amount":100},{"accountCode":"2001","direction":"credit","amount":100}]'
})

const ota = reactive({
  sn: 'SN-0001',
  sessionId: 1,
  offset: 0,
  length: 400,
  computedSha256: '',
  firmwareCode: 'fw-1',
  version: '1.0.0',
  totalSize: 1000,
  chunkSize: 400,
  checksumSha256: ''
})

const quality = reactive({
  metric: 'powerKw',
  findingId: 1,
  resolution: '已复核',
  kind: 'anomaly',
  history: '100,102,98,101,99,100',
  baselineMean: 100,
  currentMean: 105
})

const energy = reactive({
  medium: 'steam',
  temperatureC: 100,
  pressureMpa: 1,
  inputEnergy: 1000,
  lossPct: 5,
  efficiency: 0.9,
  inputs: '{"grid":1000}',
  outputs: '{"load":980}'
})

const ai = reactive({
  featureCode: 'F-1',
  currentState: 'queued',
  event: 'running',
  subjectId: 'device-1',
  variants: 'A,B',
  expected: '{"low":0.5,"high":0.5}',
  actual: '{"low":0.95,"high":0.05}'
})

const integration = reactive({
  jobId: 1,
  signature: '',
  systemCode: 'erp',
  resource: 'invoice',
  idempotencyKey: 'K-1',
  payload: '{}',
  intervalSeconds: 60
})

function show(value: unknown) {
  result.value = JSON.stringify(value, null, 2)
}

function numbers(text: string): number[] {
  return text.split(',').map(item => Number(item.trim())).filter(item => !Number.isNaN(item))
}

function jsonObject(text: string): Record<string, number> {
  try {
    return JSON.parse(text)
  } catch (error) {
    // 解析失败不再静默返回 {}：否则用户看到的是"缺少期望分布"这类与输入无关的报错
    ElMessage.error('JSON 格式错误，请检查输入')
    throw error
  }
}

async function run(action: () => Promise<unknown>) {
  busy.value = true
  try {
    show(await action())
  } catch (error) {
    result.value = String(error)
  } finally {
    busy.value = false
  }
}

function runMarket() {
  return run(() => clearMarket({
    siteId: siteId.value,
    period: market.period,
    market: market.market,
    product: market.product,
    baselineMethod: market.baselineMethod,
    baselineSamples: numbers(market.samples),
    highX: market.baselineMethod === 'high_x_of_x' ? market.highX : undefined,
    scheduledKwh: market.scheduledKwh,
    measuredKwh: market.measuredKwh,
    deadbandKwh: market.deadbandKwh,
    penaltyCoefficient: market.penaltyCoefficient
  }))
}

function runOpenPeriod() {
  return run(() => openGlPeriod(siteId.value, finance.period))
}

function runClosePeriod() {
  return run(() => closeGlPeriod(siteId.value, finance.period))
}

function runPosting() {
  return run(() => postGlEntry({
    siteId: siteId.value,
    period: finance.period,
    entryDate: `${finance.period}-01`,
    sourceType: 'manual',
    description: '平台手工过账',
    lines: JSON.parse(finance.lines)
  }))
}

function runEntries() {
  return run(() => listGlEntries(siteId.value, finance.period))
}

function runOtaPlan() {
  return run(() => planOtaSession({
    siteId: siteId.value,
    sn: ota.sn,
    firmwareCode: ota.firmwareCode,
    version: ota.version,
    totalSize: ota.totalSize,
    chunkSize: ota.chunkSize,
    checksumSha256: ota.checksumSha256
  }))
}

function runOtaList() {
  return run(() => listOtaSessions(siteId.value, ota.sn))
}

function runQualityDetect() {
  return run(() => detectDataQuality({
    siteId: siteId.value,
    metric: quality.metric,
    kind: quality.kind,
    history: numbers(quality.history),
    baselineMean: quality.kind === 'drift' ? quality.baselineMean : undefined,
    currentMean: quality.kind === 'drift' ? quality.currentMean : undefined
  }))
}

function runQualityList() {
  return run(() => listDataQualityFindings(siteId.value))
}

function runEnergy() {
  return run(() => computeEnergyBalance({
    siteId: siteId.value,
    medium: energy.medium,
    temperatureC: energy.temperatureC,
    pressureMpa: energy.pressureMpa,
    inputEnergy: energy.inputEnergy,
    lossPct: energy.lossPct,
    efficiency: energy.efficiency,
    inputs: jsonObject(energy.inputs),
    outputs: jsonObject(energy.outputs)
  }))
}

function runTraining() {
  return run(() => transitionTraining({
    siteId: siteId.value,
    featureCode: ai.featureCode,
    currentState: ai.currentState,
    event: ai.event
  }))
}

function runExperiment() {
  return run(() => assignExperiment({
    siteId: siteId.value,
    experimentCode: 'EXP-1',
    subjectId: ai.subjectId,
    variants: ai.variants.split(',').map(item => item.trim())
  }))
}

function runDrift() {
  return run(() => monitorModelDrift({
    siteId: siteId.value,
    modelVersion: 'm1',
    expected: jsonObject(ai.expected),
    actual: jsonObject(ai.actual)
  }))
}

function runSyncCreate() {
  return run(() => createSyncJob({
    siteId: siteId.value,
    systemCode: integration.systemCode,
    resource: integration.resource,
    idempotencyKey: integration.idempotencyKey,
    payload: integration.payload,
    intervalSeconds: integration.intervalSeconds
  }))
}

function runSyncList() {
  return run(() => listSyncJobs(siteId.value, integration.systemCode))
}

function runReversal() {
  return run(() => reverseGlEntry({
    siteId: siteId.value,
    period: finance.period,
    entryNo: finance.entryNo,
    entryDate: `${finance.period}-01`,
    reason: finance.reason
  }))
}

function runOtaChunk() {
  return run(() => acceptOtaChunk(ota.sessionId, ota.offset, ota.length))
}

function runOtaResume() {
  return run(() => getOtaResumeOffset(ota.sessionId))
}

function runOtaVerify() {
  return run(() => verifyOtaSession(ota.sessionId, ota.computedSha256))
}

function runOtaComplete() {
  return run(() => completeOtaSession(ota.sessionId))
}

function runOtaRollback() {
  return run(() => rollbackOtaSession(ota.sessionId, {
    successRate: 0.99,
    latencyPenaltyMs: 100
  }))
}

function runQualityResolve() {
  return run(() => resolveDataQualityFinding(quality.findingId, 'handled', quality.resolution))
}

function runQualityIgnore() {
  return run(() => resolveDataQualityFinding(quality.findingId, 'ignored', quality.resolution))
}

function runFeatureVersion() {
  return run(() => nextFeatureVersion(siteId.value, ai.featureCode))
}

function runSyncComplete() {
  return run(() => completeSyncJob(integration.jobId, true))
}

function runSyncCallback() {
  return run(() => verifyIntegrationCallback({
    secret: 'platform-secret',
    timestamp: Math.floor(Date.now() / 1000),
    payload: integration.payload,
    signature: integration.signature
  }))
}

function runInterlock() {
  return run(() => checkInterlock(siteId.value, deviceId.value))
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.toolbar-label {
  font-size: 13px;
  color: var(--text-muted);
}
.form {
  max-width: 620px;
}
.result {
  margin-top: 12px;
  padding: 12px;
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.6;
  max-height: 420px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
