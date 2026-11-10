<template>
  <div class="ai-card">
    <div class="card-head">
      <span class="card-title">AI 运营诊断</span>
      <span class="card-sub">基于近 7 天收益、在途告警与次日预测，经大模型生成</span>
      <AiSiteSelect v-model="siteId" />
    </div>

    <div v-if="!loading && !error && result" class="insight-meta">
      <span class="meta-note">
        {{ result.enabled ? `模型：${result.model || '-'}` : '大模型未启用' }} ·
        生成于 {{ fmtTime(result.generatedAt) }}
      </span>
      <el-button size="small" :loading="loading" @click="fetchInsight(true)">重新生成</el-button>
    </div>

    <el-alert
      v-if="error"
      type="error"
      :closable="false"
      show-icon
      :title="error"
      class="insight-error"
    >
      <template #default>
        <el-button size="small" @click="fetchInsight(forceRefresh)">重试</el-button>
      </template>
    </el-alert>

    <div v-loading="loading" class="insight-body">
      <template v-if="result">
        <!-- LLM 输出按行渲染为纯文本结构（不注入 HTML，防模型输出带脚本） -->
        <template v-for="(line, i) in lines" :key="i">
          <h4 v-if="line.type === 'h'" class="insight-h">{{ line.text }}</h4>
          <p v-else-if="line.type === 'li'" class="insight-li">{{ line.text }}</p>
          <p v-else-if="line.type === 'p'" class="insight-p">{{ line.text }}</p>
        </template>
        <p v-if="!lines.length" class="insight-p">{{ result.content }}</p>
      </template>
      <el-empty
        v-else-if="!loading && !error"
        :image-size="60"
        description="选择站点后生成诊断"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import AiSiteSelect from './AiSiteSelect.vue'
import { getAiInsight, type AiInsight } from '@/api/ai'

const siteId = ref<number | null>(null)
const result = ref<AiInsight | null>(null)
const loading = ref(false)
const error = ref('')
const forceRefresh = ref(false)

interface Line {
  type: 'h' | 'li' | 'p'
  text: string
}

/** 极简 Markdown 行解析：## 标题、-/* 列表、其余段落；纯文本渲染避免 v-html */
const lines = computed<Line[]>(() => {
  const md = result.value?.content
  if (!md) return []
  return md
    .split(/\r?\n/)
    .map((raw) => raw.trim())
    .filter((l) => l.length > 0)
    .map<Line>((l) => {
      if (l.startsWith('##')) return { type: 'h', text: l.replace(/^#+\s*/, '') }
      if (l.startsWith('# ')) return { type: 'h', text: l.replace(/^#+\s*/, '') }
      if (l.startsWith('- ') || l.startsWith('* ')) return { type: 'li', text: l.slice(2) }
      return { type: 'p', text: l }
    })
})

function fmtTime(iso: string): string {
  if (!iso) return '-'
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString('zh-CN')
}

async function fetchInsight(refresh: boolean) {
  if (siteId.value == null) return
  forceRefresh.value = refresh
  loading.value = true
  error.value = ''
  try {
    result.value = await getAiInsight(siteId.value, refresh)
  } catch (e) {
    // 网络/网关故障以错误态展示可重试；业务未启用由 enabled=false 表达
    error.value = e instanceof Error ? e.message : '诊断生成失败，请稍后重试'
    result.value = null
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  watch(siteId, (id) => {
    if (id != null) void fetchInsight(false)
  })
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
.insight-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}
.meta-note {
  font-size: 12px;
  color: var(--text-secondary);
}
.insight-error {
  margin-bottom: 8px;
}
.insight-body {
  min-height: 80px;
}
.insight-h {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  margin: 12px 0 6px;
}
.insight-li {
  font-size: 13px;
  color: var(--text-primary);
  line-height: 1.7;
  margin: 2px 0 2px 14px;
}
.insight-li::before {
  content: '• ';
  color: var(--el-color-primary);
}
.insight-p {
  font-size: 13px;
  color: var(--text-primary);
  line-height: 1.7;
  margin: 4px 0;
}
</style>
