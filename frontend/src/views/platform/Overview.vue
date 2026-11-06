<template>
  <PageContainer>
    <template #title>平台运营概览</template>
    <template #description>租户 / 站点 / 设备 / 告警 / 授权全景</template>

    <el-row :gutter="16">
      <el-col :span="4" v-for="card in statCards" :key="card.label">
        <div class="stat-card">
          <div class="stat-num">{{ card.value }}</div>
          <div class="stat-label">{{ card.label }}</div>
        </div>
      </el-col>
    </el-row>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>授权到期提醒（30 天内）</template>
      <el-table :data="(data.data.value as PlatformOverview | null)?.licenseExpiring ?? []" size="small" empty-text="暂无即将到期的授权">
        <el-table-column prop="tenant_id" label="租户 ID" width="100" />
        <el-table-column prop="module_name" label="模块" width="120" />
        <el-table-column label="到期日" width="120">
          <template #default="{ row }">{{ row.expires_at?.slice(0, 10) }}</template>
        </el-table-column>
        <el-table-column label="剩余天数" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.expired" type="danger" size="small">已过期</el-tag>
            <el-tag v-else :type="daysLeft(row.expires_at) < 7 ? 'danger' : 'warning'" size="small">
              {{ daysLeft(row.expires_at) }} 天
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default>
            <el-button size="small" text type="primary" @click="$router.push('/admin/licenses')">去续费</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>租户开通全景</template>
      <el-table :data="tenants" size="small">
        <el-table-column prop="tenant_name" label="租户" min-width="140" show-overflow-tooltip />
        <el-table-column prop="tenant_id" label="ID" width="70" />
        <el-table-column prop="site_count" label="站点数" width="80" />
        <!-- 功能模块：摘要徽标 + 点击开抽屉（模块按功能域分组清单，不再标签墙堆叠） -->
        <el-table-column label="功能模块" min-width="150">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="openDrawer(row)">
              <el-tag size="small" type="info" effect="plain">
                已开通 {{ enabledModules(row).length }}/{{ catalogCount }}
              </el-tag>
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openSite(row)">查看站点</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>平台告警（未恢复）</template>
      <el-table :data="alerts" size="small" empty-text="暂无未恢复告警">
        <el-table-column label="级别" width="90">
          <template #default="{ row }">
            <!-- 后端真实枚举 urgent/important/info（SQL 直出），critical/warning 是错误映射 -->
            <el-tag :type="row.level === 'urgent' ? 'danger' : row.level === 'important' ? 'warning' : 'info'" size="small">
              {{ row.level === 'urgent' ? '紧急' : row.level === 'important' ? '重要' : '提示' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="租户" width="70">
          <template #default="{ row }">{{ row.tenant_id }}</template>
        </el-table-column>
        <el-table-column label="站点" width="70">
          <template #default="{ row }">{{ row.site_id ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="message" label="内容" min-width="220" show-overflow-tooltip />
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatTime(row.occur_time) }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 功能模块抽屉：查看 + 开通/续费/吊销 + 签发激活码 -->
    <ModuleDrawer
      v-model="drawerVisible"
      :tenant-id="drawerTenantId"
      :tenant-name="drawerTenantName"
      @changed="reload"
    />
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import PageContainer from '@/components/PageContainer.vue'
import ModuleDrawer from '@/views/platform/components/ModuleDrawer.vue'
import { usePageData } from '@/composables/usePageData'
import { getPlatformOverview, type PlatformOverview } from '@/api/platform'
import { getLicenseCatalog } from '@/api/license'

const router = useRouter()
const data = usePageData<PlatformOverview>(() => getPlatformOverview())

/** 功能模块总数（ModuleCatalog 注册表口径，抽屉/徽标分母） */
const catalogCount = ref(16)
onMounted(async () => {
  const catalog = await getLicenseCatalog()
  if (catalog?.length) catalogCount.value = catalog.length
})

const drawerVisible = ref(false)
const drawerTenantId = ref(0)
const drawerTenantName = ref('')

function openDrawer(row: { tenant_id: number; tenant_name: string }) {
  drawerTenantId.value = row.tenant_id
  drawerTenantName.value = row.tenant_name
  drawerVisible.value = true
}

/** 已开通功能模块数（排除 admin 基础模块；modules 缺失时按 0 计） */
function enabledModules(row: { modules?: { module_code?: string }[] | null }) {
  return (row.modules ?? []).filter((m) => m.module_code !== 'admin')
}

/** 抽屉内开通/续费/吊销后刷新概览（到期提醒/模块数同步） */
function reload() {
  data.reload?.()
}

const statCards = computed(() => {
  const d = data.data.value
  if (!d) return []
  return [
    { label: '租户数', value: d.tenantCount },
    { label: '站点数', value: d.siteCount },
    { label: '设备总数', value: d.deviceCount },
    { label: '在线设备', value: d.deviceOnline },
    { label: '活动告警', value: d.alertActive },
    { label: '授权到期', value: (d.licenseExpiring ?? []).length },
  ]
})

const tenants = computed(() => (data.data.value as PlatformOverview | null)?.tenants ?? [])
const alerts = computed(() => (data.data.value as PlatformOverview | null)?.recentAlerts ?? [])

function formatTime(t: string): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '-'
}

function daysLeft(expiresAt: string): number {
  if (!expiresAt) return 0
  return Math.max(0, Math.ceil((new Date(expiresAt).getTime() - Date.now()) / 86400000))
}

/** 平台概览 → 租户 → 站点：带租户参数跳首页概览，后端按租户站点范围返回数据 */
function openSite(row: { tenant_id: number; tenant_name: string }) {
  router.push({
    path: '/dashboard',
    query: { tenantId: String(row.tenant_id), tenantName: row.tenant_name },
  })
}
</script>

<style scoped>
.stat-card {
  background: var(--bg-page, #f5f7fa);
  border-radius: 8px;
  padding: 18px;
  text-align: center;
}
.stat-num {
  font-size: 28px;
  font-weight: 700;
}
.stat-label {
  color: var(--text-secondary, #909399);
  font-size: 13px;
  margin-top: 4px;
}
</style>
