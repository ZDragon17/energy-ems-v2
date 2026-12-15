<template>
  <PageContainer>
    <template #title>账单与月结</template>
    <template #description>按站点查看月账单、收款记录与封账状态；生成与确认仅管理员可操作。</template>
    <template #actions>
      <el-button @click="router.push('/revenue/report')">返回收益报表</el-button>
    </template>
    <el-alert v-if="siteError" type="error" :closable="false" show-icon title="站点列表加载失败"
      :description="siteError">
      <template #default><el-button size="small" type="primary" @click="reload">重试</el-button></template>
    </el-alert>
    <el-card shadow="never" class="scope-card">
      <div class="scope-row">
        <span class="scope-label">站点范围</span>
        <el-select v-model="siteId" clearable filterable placeholder="全部站点" style="width: 260px"
          :loading="siteLoading" @change="onSiteChange">
          <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
        </el-select>
        <span class="scope-tip">从站点详情跳转时会自动带入站点</span>
      </div>
    </el-card>
    <BillAdminTab :site-id="siteId" />
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import PageContainer from '@/components/PageContainer.vue'
import BillAdminTab from '@/components/report/BillAdminTab.vue'
import { useSiteOptions } from '@/components/report/useSiteOptions'

const route = useRoute()
const router = useRouter()
const { sites, loading: siteLoading, error: siteError, reload } = useSiteOptions()
const siteId = ref<number | undefined>(undefined)

watch(() => route.query.siteId, (id) => {
  const parsed = Number(id)
  siteId.value = Number.isFinite(parsed) && parsed > 0 ? parsed : undefined
}, { immediate: true })

function onSiteChange(id: number | undefined) {
  const query = { ...route.query }
  if (id == null) delete query.siteId
  else query.siteId = String(id)
  void router.replace({ path: route.path, query })
}
</script>

<style scoped>
.scope-card { margin-bottom: 16px; }
.scope-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.scope-label { font-size: 13px; color: var(--text-secondary); }
.scope-tip { font-size: 12px; color: var(--text-muted); }
</style>
