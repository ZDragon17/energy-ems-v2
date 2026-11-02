<template>
  <PageContainer>
    <template #title>充电桩监控</template>
    <template #description>各充电桩实时状态 · 数据每 30 秒自动刷新</template>

    <div v-if="error" class="state-block">
      <el-empty :image-size="80" :description="error">
        <el-button type="primary" @click="reload">重试</el-button>
      </el-empty>
    </div>
    <el-empty v-else-if="!loading && !chargers.length" description="暂无充电桩数据" :image-size="80" />
    <el-row v-else v-loading="loading" :gutter="16">
      <el-col v-for="c in chargers" :key="c.id" :span="6" style="margin-bottom: 16px">
        <div class="charger-card" :class="c.status">
          <div class="head">
            <span class="name">{{ c.name }}</span>
            <StatusTag :value="c.status" />
          </div>
          <div class="row">
            <span class="k">当前功率</span>
            <span class="v">{{ c.powerKw == null ? '--' : fmtNum(c.powerKw) }} kW</span>
          </div>
          <div class="spark">
            <span class="k">状态灯</span>
            <span class="dot" :class="c.status" />
          </div>
        </div>
      </el-col>
    </el-row>
  </PageContainer>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import PageContainer from '@/components/PageContainer.vue'
import { usePolling } from '@/composables/usePageData'
import StatusTag from '@/components/StatusTag.vue'
import { fmtNum } from '@/utils/format'
import request from '@/api/request'

/**
 * 后端正在调整 /dashboard/chargers 契约：soc 删除、status 改 charging/idle/offline。
 * 前端按新契约渲染并容忍旧响应：soc 字段忽略不读；status 缺失回退 'idle'。
 */
type ChargerStatus = 'charging' | 'idle' | 'offline' | 'fault'

interface Charger {
  id: number
  name: string
  status: ChargerStatus
  powerKw: number | null
}

const chargers = ref<Charger[]>([])
const loading = ref(false)
const error = ref('')

async function reload() {
  loading.value = true
  error.value = ''
  try {
    const list = await request.get<unknown, Charger[]>('/dashboard/chargers')
    chargers.value = (Array.isArray(list) ? list : []).map((d, i) => ({
      id: d.id ?? i + 1,
      // 名称缺失显示 --，不编造编号
      name: d.name ?? '--',
      status: (d.status as ChargerStatus) ?? 'idle',
      powerKw: d.powerKw ?? null
    }))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

void reload()
// BasicLayout 用 keep-alive 缓存页面，切走不触发 onUnmounted；usePolling 在 deactivated/页面隐藏时暂停
usePolling(reload, 30_000)
</script>

<style scoped>
.charger-card {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  padding: 16px;
  border-top-width: 3px;
}
.charger-card.idle { border-top-color: var(--info-500); }
.charger-card.charging { border-top-color: var(--success-500); }
.charger-card.fault { border-top-color: var(--danger-500); }
.charger-card.offline { border-top-color: var(--border-base); }
.head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.name { font-weight: 600; font-size: 15px; color: var(--text-primary); }
.row { display: flex; justify-content: space-between; padding: 4px 0; font-size: 13px; }
.k { color: var(--text-secondary); }
.v { color: var(--text-primary); font-weight: 500; font-variant-numeric: tabular-nums; }
.spark { display: flex; justify-content: space-between; align-items: center; padding: 4px 0 0; }
.dot { width: 10px; height: 10px; border-radius: 50%; }
.dot.idle { background: var(--info-500); }
.dot.charging { background: var(--success-500); animation: pulse 1.5s ease-in-out infinite; }
.dot.fault { background: var(--danger-500); animation: pulse 0.8s ease-in-out infinite; }
.dot.offline { background: var(--border-base); }
@keyframes pulse {
  50% { opacity: 0.35; }
}
.state-block {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  padding: 32px;
}
</style>
