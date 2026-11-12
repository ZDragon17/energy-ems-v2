<template>
  <el-drawer v-model="visible" title="站点就绪度" size="520px" @open="load">
    <el-alert
      v-if="data && !data.ready"
      type="warning"
      :closable="false"
      show-icon
      title="该站点尚未就绪"
      description="下列「待补齐」项会影响计费、告警或收益，请按提示补齐后再出正式账单。"
      style="margin-bottom: 12px"
    />
    <el-alert
      v-else-if="data"
      type="success"
      :closable="false"
      show-icon
      title="该站点已就绪，可以正常出账与告警"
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
  </el-drawer>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import request from '@/api/request'

interface ReadinessItem {
  key: string
  label: string
  status: 'ok' | 'todo' | 'warn'
  detail: string
  action: string | null
}

interface Readiness {
  siteId: number
  siteName: string
  ready: boolean
  todoCount: number
  warnCount: number
  items: ReadinessItem[]
}

const visible = defineModel<boolean>({ default: false })
const router = useRouter()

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
let siteId: number | null = null

function open(site: { id: number }) {
  siteId = site.id
  data.value = null
}

defineExpose({ open })

async function load() {
  if (siteId == null) return
  loading.value = true
  try {
    data.value = await request.get<unknown, Readiness>('/dashboard/site-readiness', { params: { siteId } })
  } catch {
    data.value = null
  } finally {
    loading.value = false
  }
}

function goAction(action: string) {
  const path = ACTION_ROUTE[action]
  if (!path) return
  visible.value = false
  void router.push(path)
}
</script>
