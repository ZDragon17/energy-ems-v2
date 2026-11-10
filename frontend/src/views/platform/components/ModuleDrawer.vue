<template>
  <el-drawer :model-value="modelValue" :title="drawerTitle" size="520px" @close="close">
    <!-- 模块分组清单：按功能域分组，每模块一行（图标+名称+状态+开通/续费/吊销） -->
    <div v-loading="loading" style="min-height: 200px">
      <template v-if="statuses.length">
        <div v-for="g in groups" :key="g" class="mod-group">
          <div class="group-title">
            {{ g }}
            <span v-if="g === '平台管理'" class="platform-hint">平台面 · 客户不可见</span>
          </div>
          <div v-for="m in grouped(g)" :key="m.code" class="mod-row">
            <el-icon class="mod-icon"><component :is="iconOf(m.code)" /></el-icon>
            <span class="mod-name">{{ m.name }}</span>
            <div class="mod-right">
              <template v-if="m.tier === 'FREE'">
                <el-tag size="small" type="success" effect="plain">已开通</el-tag>
              </template>
              <template v-else>
                <el-tag size="small" :type="m.granted ? (m.expired ? 'danger' : 'success') : 'info'" effect="plain">
                  {{ m.expired ? '已过期' : m.granted ? '已开通' : '未开通' }}
                </el-tag>
                <span v-if="m.expiresAt" class="exp-date">{{ m.expiresAt.slice(0, 10) }}</span>
                <!-- 方案A（2026-11-05）：付费模块禁止直接开通（后端 grant 已拒 premium），
                     开通/续费统一走签发激活码 → 客户自助激活，杜绝平台操作绕过付费凭证 -->
                <el-button
                  v-if="!m.granted || m.expired"
                  size="small"
                  text
                  type="primary"
                  @click="openGenerateFor(m)"
                >签发激活码</el-button>
                <el-button
                  v-else-if="userStore.isSuperAdmin"
                  size="small"
                  text
                  @click="openGenerateFor(m)"
                >续费（签发码）</el-button>
                <el-button
                  v-if="m.granted && userStore.isSuperAdmin"
                  size="small"
                  text
                  type="danger"
                  @click="revoke(m)"
                >吊销</el-button>
              </template>
            </div>
          </div>
        </div>
      </template>
      <el-empty v-else-if="!loading" description="暂无模块数据" />
    </div>

    <!-- 签发激活码（离线交付） -->
    <template #footer>
      <el-button @click="close">关闭</el-button>
      <el-button type="primary" plain :loading="generating" @click="genVisible = true">签发激活码</el-button>
    </template>

    <!-- 签发激活码对话框（方案A：付费模块开通/续费唯一入口，签发码交客户自助激活） -->
    <el-dialog v-model="genVisible" title="签发激活码" width="560px" append-to-body>
      <el-form label-width="80px" size="small">
        <el-form-item label="付费模块">
          <el-checkbox-group v-model="genModules">
            <el-checkbox v-for="d in premiumDefs" :key="d.code" :value="d.code">{{ d.name }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="到期日">
          <el-date-picker v-model="genExpiry" value-format="YYYY-MM-DD" style="width: 180px" />
        </el-form-item>
      </el-form>
      <div v-if="genCode" class="gen-result">
        <el-input :model-value="genCode" type="textarea" :rows="3" readonly />
        <el-button size="small" style="margin-top: 8px" @click="copyCode">复制</el-button>
      </div>
      <template #footer>
        <el-button @click="genVisible = false">关闭</el-button>
        <el-button type="primary" :loading="generating" @click="onGenerate">生成激活码</el-button>
      </template>
    </el-dialog>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getLicenseStatus, getLicenseCatalog, generateLicenseCode,
  revokeLicense, groupOf, type LicenseStatus, type ModuleDef
} from '@/api/license'
import { useUserStore } from '@/stores/user'

const props = defineProps<{
  modelValue: boolean
  tenantId: number
  tenantName: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'changed'): void
}>()

const userStore = useUserStore()

const statuses = ref<LicenseStatus[]>([])
const premiumDefs = ref<ModuleDef[]>([])
const loading = ref(false)
const generating = ref(false)
const genVisible = ref(false)
const genModules = ref<string[]>([])
const genExpiry = ref('')
const genCode = ref('')

const drawerTitle = computed(() => `功能模块 · ${props.tenantName}`)

/** 模块图标（Element Plus 全局注册图标名） */
const MODULE_ICONS: Record<string, string> = {
  dashboard: 'Odometer',
  alert: 'Bell',
  asset: 'Box',
  admin: 'Setting',
  energy: 'DataLine',
  storage: 'Histogram',
  compute: 'Cpu',
  revenue: 'Money',
  reports: 'Document',
  carbon: 'Odometer',
  demand: 'TrendCharts',
  oneline: 'Connection',
  workorder: 'Tickets',
  evcs: 'Lightning',
  vpp: 'Share',
  bigscreen: 'Monitor',
}
function iconOf(code: string): string {
  return MODULE_ICONS[code] ?? 'Document'
}

/** 分组顺序：按目录顺序去重保序（服务端 group 优先，旧版后端缺失时回退本地映射） */
const groups = computed(() => {
  const seen: string[] = []
  for (const s of statuses.value) {
    const g = groupOf(s.code, s.group)
    if (!seen.includes(g)) seen.push(g)
  }
  return seen
})

function grouped(g: string): LicenseStatus[] {
  return statuses.value.filter((s) => groupOf(s.code, s.group) === g)
}

function close() {
  emit('update:modelValue', false)
}

async function load() {
  if (!props.modelValue) return
  loading.value = true
  try {
    statuses.value = (await getLicenseStatus(props.tenantId)) ?? []
    if (!premiumDefs.value.length) {
      premiumDefs.value = ((await getLicenseCatalog()) ?? []).filter((d) => d.tier === 'PREMIUM')
    }
  } finally {
    loading.value = false
  }
}

watch(() => props.modelValue, (v) => { if (v) load() })

/** 打开签发激活码对话框并预选目标模块（方案A：付费模块开通/续费唯一入口） */
function openGenerateFor(m: LicenseStatus) {
  genModules.value = [m.code]
  genExpiry.value = ''
  genCode.value = ''
  genVisible.value = true
}

async function revoke(m: LicenseStatus) {
  try {
    await ElMessageBox.confirm(
      `吊销「${m.name}」？吊销后该功能立即对 ${props.tenantName} 不可用。`,
      '确认吊销', { type: 'warning' },
    )
  } catch {
    return
  }
  await revokeLicense(props.tenantId, m.code)
  ElMessage.success('已吊销')
  await load()
  emit('changed')
}

async function onGenerate() {
  if (!genModules.value.length) {
    ElMessage.warning('请选择至少一个模块')
    return
  }
  if (!genExpiry.value) {
    ElMessage.warning('请选择到期日')
    return
  }
  generating.value = true
  try {
    const res = await generateLicenseCode(props.tenantId, genModules.value, genExpiry.value)
    genCode.value = res.code
  } finally {
    generating.value = false
  }
}

function copyCode() {
  navigator.clipboard.writeText(genCode.value)
  ElMessage.success('已复制')
}
</script>

<style scoped>
.mod-group {
  margin-bottom: 18px;
}
.group-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 6px;
  display: flex;
  align-items: center;
  gap: 8px;
}
.platform-hint {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}
.mod-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 8px;
  border-radius: 6px;
  transition: background 0.15s;
}
.mod-row:hover {
  background: var(--el-fill-color-light);
}
.mod-icon {
  font-size: 17px;
  color: var(--el-color-primary);
  flex-shrink: 0;
}
.mod-name {
  flex: 1;
  font-size: 14px;
}
.mod-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.exp-date {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.gen-result {
  margin-top: 8px;
}
</style>
