<template>
  <div class="ai-card">
    <div class="card-head">
      <span class="card-title">预测回测准确率</span>
      <span class="card-sub">用昨日之前数据预测昨日，对比昨日实测（MAPE，越低越准）</span>
      <AiSiteSelect v-model="siteId" />
    </div>

    <AiErrorAlert
      label="准确率回测"
      :biz-error="load.bizError.value"
      :fail-error="load.failError.value"
      @retry="load.load(siteId)"
    />

    <div v-loading="load.loading.value">
      <div v-if="report" class="acc-grid">
        <div class="acc-item">
          <span class="acc-label">负荷 MAPE</span>
          <span class="acc-value" :class="levelClass(report.loadMape)">{{ fmtMape(report.loadMape) }}</span>
          <span class="acc-sub">{{ report.loadHours }} 个可比小时 · {{ report.loadBasis }}</span>
        </div>
        <div class="acc-item">
          <span class="acc-label">光伏 MAPE</span>
          <span class="acc-value" :class="levelClass(report.pvMape)">{{ fmtMape(report.pvMape) }}</span>
          <span class="acc-sub">
            {{ report.pvBasis ? `${report.pvHours} 个可比小时 · ${report.pvBasis}` : '站点无逆变器或无发电数据' }}
          </span>
        </div>
        <div class="acc-item acc-date">
          <span class="acc-label">回测目标日</span>
          <span class="acc-value">{{ report.targetDate }}</span>
        </div>
      </div>
      <el-empty
        v-else-if="!load.loading.value && !load.bizError.value && !load.failError.value"
        :image-size="60"
        description="暂无回测数据"
      />
    </div>

    <div class="acc-note">
      实测为 0 的小时不计入（光伏夜间/负荷停机时段），避免除零放大误差；MAPE 为 null 表示无可比小时。
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import AiSiteSelect from './AiSiteSelect.vue'
import AiErrorAlert from './AiErrorAlert.vue'
import { useSiteScopedLoad } from './useSiteScopedLoad'
import { getForecastAccuracy, type AccuracyReport } from '@/api/ai'

const siteId = ref<number | null>(null)
const load = useSiteScopedLoad<AccuracyReport>((id) => getForecastAccuracy(id))
const report = load.data

function fmtMape(v: number | null): string {
  if (v == null) return '无数据'
  return `${v.toFixed(2)}%`
}

/** 精度分级：≤10% 绿色、≤20% 橙色、其余红色 */
function levelClass(v: number | null): string {
  if (v == null) return 'muted'
  if (v <= 10) return 'good'
  if (v <= 20) return 'warn'
  return 'bad'
}

onMounted(() => {
  watch(siteId, (id) => void load.load(id))
  if (siteId.value != null) {
    void load.load(siteId.value)
  }
})
</script>

<style scoped>
.ai-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px;
}
.card-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.card-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
}
.card-sub {
  font-size: 12px;
  color: var(--text-secondary);
  flex: 1;
}
.acc-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
}
.acc-item {
  flex: 1 1 180px;
  display: flex;
  flex-direction: column;
  padding: 12px;
  border: 1px solid var(--border-base);
  border-radius: 8px;
}
.acc-label {
  font-size: 12px;
  color: var(--text-secondary);
}
.acc-value {
  font-size: 24px;
  font-weight: 600;
  margin: 6px 0;
}
.acc-value.good {
  color: var(--el-color-success);
}
.acc-value.warn {
  color: var(--el-color-warning);
}
.acc-value.bad {
  color: var(--el-color-danger);
}
.acc-value.muted {
  color: var(--text-secondary);
}
.acc-sub {
  font-size: 11px;
  color: var(--text-secondary);
  line-height: 1.5;
}
.acc-note {
  margin-top: 12px;
  font-size: 11px;
  color: var(--text-secondary);
}
</style>
