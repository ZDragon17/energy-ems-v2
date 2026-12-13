<template>
  <PageContainer title="设备接入向导" description="站点 → 产品类型 → 设备信息 三步接入">
    <div class="wizard">
      <el-steps :active="step" finish-status="success" align-center style="margin-bottom: 24px">
        <el-step title="选择站点" />
        <el-step title="选择产品类型" />
        <el-step title="填写设备信息" />
      </el-steps>

      <div v-if="step === 0" class="step-block">
        <el-form label-width="100px">
          <el-form-item label="所属站点" required>
            <el-select v-model="form.siteId" placeholder="请选择站点" style="width: 100%">
              <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
            </el-select>
          </el-form-item>
        </el-form>
        <div class="step-nav">
          <el-button type="primary" :disabled="!form.siteId" @click="step = 1">下一步</el-button>
        </div>
      </div>

      <div v-else-if="step === 1">
        <el-row :gutter="16">
          <el-col v-for="p in categoryOptions" :key="p.value" :span="6">
            <el-card
              shadow="hover"
              :class="['prod-card', { active: form.category === p.value }]"
              @click="form.category = p.value"
            >
              <div class="prod-name">{{ p.label }}</div>
              <div class="prod-desc">{{ p.desc }}</div>
            </el-card>
          </el-col>
        </el-row>
        <div class="step-nav">
          <el-button @click="step = 0">上一步</el-button>
          <el-button type="primary" :disabled="!form.category" :loading="productsLoading" @click="enterInfo">
            下一步
          </el-button>
        </div>
      </div>

      <div v-else-if="step === 2" class="step-block">
        <el-form label-width="100px">
          <el-form-item label="产品模板" required>
            <el-select v-model="form.productId" placeholder="请选择产品模板" style="width: 100%" :loading="productsLoading">
              <el-option
                v-for="p in products"
                :key="p.id"
                :label="`${p.manufacturer ? p.manufacturer + ' · ' : ''}${p.name}${p.model ? ' / ' + p.model : ''}`"
                :value="p.id"
              />
            </el-select>
            <div v-if="!productsLoading && !products.length" class="prod-hint">
              该分类下暂无产品模板，请先在「系统管理 → 产品物模型」创建
            </div>
          </el-form-item>
          <el-form-item label="设备 SN" required>
            <el-input v-model="form.sn" placeholder="如 SN-2026-0001" />
          </el-form-item>
          <el-form-item label="设备名称" required>
            <el-input v-model="form.name" placeholder="如 1# 充电桩" />
          </el-form-item>
          <el-form-item label="通信协议" required>
            <el-radio-group v-model="form.protocol">
              <el-radio value="modbus">Modbus</el-radio>
              <el-radio value="mqtt">MQTT</el-radio>
              <el-radio value="iec104">IEC 60870-5-104</el-radio>
            </el-radio-group>
          </el-form-item>
        </el-form>
        <div class="step-nav">
          <el-button @click="step = 1">上一步</el-button>
          <el-button type="primary" :loading="submitting" @click="submit">提交接入</el-button>
        </div>
      </div>

      <div v-else class="step-block">
        <el-result icon="success" title="接入成功" sub-title="设备已提交，请前往设备列表查看">
          <template #extra>
            <el-button type="primary" @click="goDevices">前往设备列表</el-button>
          </template>
        </el-result>
        <!-- 直连上报密钥：设备侧 MQTT/HTTP 认证要用；明文仅签发时可见，当场复制 -->
        <div v-if="apiKey" class="key-panel">
          <div class="key-title">设备上报密钥（仅此一次展示，请复制保存）</div>
          <div class="key-row">
            <code class="key-text">{{ apiKey }}</code>
            <el-button size="small" type="primary" link @click="copyKey">复制</el-button>
          </div>
          <div class="key-hint">设备经 MQTT/HTTP 直连上报时以该 Key 认证；遗失后可在设备详情页重新签发。</div>
        </div>
      </div>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import request from '@/api/request'
import { listDeviceTypes, listProducts, listProductsByCategory, type ProductTemplate } from '@/api/product'
import { listSites, type Site } from '@/api/site'
import { issueDeviceKey } from '@/api/deviceAuth'

const router = useRouter()
const step = ref(0)
const submitting = ref(false)
const sites = ref<Site[]>([])
const products = ref<ProductTemplate[]>([])
const productsLoading = ref(false)

interface CategoryOption {
  value: string
  label: string
  desc: string
}

/** 已知品类的展示名；其余品类用 category 原文展示 */
const CATEGORY_META: Record<string, { label: string; desc: string }> = {
  pcs: { label: '储能变流器', desc: 'PCS · 储能充放电控制' },
  inverter: { label: '光伏逆变器', desc: 'Inverter · 光伏发电接入' },
  meter: { label: '电表', desc: 'Meter · 计量与关口表' },
  charger: { label: '充电桩', desc: 'Charger · 直流/交流充电' }
}

// 兜底四类：产品列表拉取失败/为空时仍可走完向导
const DEFAULT_CATEGORIES: CategoryOption[] = Object.entries(CATEGORY_META).map(([value, meta]) => ({
  value,
  ...meta
}))

const categoryOptions = ref<CategoryOption[]>(DEFAULT_CATEGORIES)

const form = reactive({
  siteId: undefined as number | undefined,
  category: '',
  productId: undefined as number | undefined,
  sn: '',
  name: '',
  // 协议字典来源：后端 ProtocolRegistry 已注册的接入协议（modbus/mqtt/iec104），新增协议需同步此处
  protocol: 'modbus' as 'modbus' | 'mqtt' | 'iec104'
})

onMounted(async () => {
  try {
    const r = await listSites({ pageNum: 1, pageSize: 100 })
    sites.value = (r.records ?? r.list ?? []) as Site[]
  } catch {
    /* 下拉空态 */
  }
  // 品类卡优先取设备类型字典（V65 平台维护面，admin/device-types）；字典不可用时
  // 回落「产品 category 去重」，再兜底内置四类——新增品类零前端改动
  try {
    const types = await listDeviceTypes()
    if (types.length) {
      categoryOptions.value = types
        .filter((t) => t.enabled === 1)
        .map((t) => ({ value: t.code, label: t.name, desc: t.description || '产品分类' }))
    }
  } catch {
    try {
      const all = (await listProducts()) || []
      const cats = [...new Set(all.map((p) => p.category))].filter(Boolean)
      if (cats.length) {
        categoryOptions.value = cats.map((c) => ({ value: c, ...(CATEGORY_META[c] ?? { label: c, desc: '产品分类' }) }))
      }
    } catch {
      /* 保留兜底四类 */
    }
  }
})

/** 进入设备信息步：按所选分类拉产品模板（提交需 productId，后端必填校验） */
async function enterInfo() {
  productsLoading.value = true
  form.productId = undefined
  try {
    products.value = await listProductsByCategory(form.category)
    step.value = 2
  } catch {
    /* error shown by interceptor；停留在分类步可重试 */
  } finally {
    productsLoading.value = false
  }
}

async function submit() {
  if (!form.productId || !form.sn || !form.name) {
    ElMessage.warning('请选择产品模板并填写设备 SN 与名称')
    return
  }
  submitting.value = true
  try {
    // 后端 DeviceInstanceRequest 必填 productId（设备类型经产品模板 category 关联）
    const dev = (await request.post<unknown, { id: number }>('/devices', {
      siteId: form.siteId,
      productId: form.productId,
      sn: form.sn,
      name: form.name,
      protocol: form.protocol
    })) ?? { id: 0 }
    ElMessage.success('设备接入成功')
    step.value = 3
    // 签发上报密钥（失败不阻断流程：详情页可随时补签）
    try {
      const res = await issueDeviceKey(dev.id)
      apiKey.value = res.key
    } catch {
      /* 拦截器已提示；密钥留空，引导去详情页签发 */
    }
  } catch {
    /* error shown by interceptor */
  } finally {
    submitting.value = false
  }
}

const apiKey = ref('')

async function copyKey() {
  try {
    await navigator.clipboard.writeText(apiKey.value)
    ElMessage.success('已复制到剪贴板')
  } catch {
    ElMessage.warning('复制失败，请手动选中复制')
  }
}

function goDevices() {
  router.push('/asset/devices')
}
</script>

<style scoped>
.wizard {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  padding: 24px;
}
.step-block {
  max-width: 560px;
  margin: 0 auto;
}
.step-nav {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
.prod-card {
  cursor: pointer;
  text-align: center;
  transition: border-color 0.2s;
}
.prod-card.active {
  border-color: var(--brand-600);
}
.prod-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 6px;
}
.prod-desc {
  color: var(--text-secondary);
  font-size: 12px;
}
.prod-hint {
  color: var(--warning, #d97706);
  font-size: 12px;
  margin-top: 4px;
}
.key-panel {
  margin-top: 16px;
  padding: 12px 16px;
  border: 1px solid var(--warning, #d97706);
  border-radius: 6px;
  text-align: left;
}
.key-title {
  font-weight: 600;
  color: var(--warning, #d97706);
  font-size: 13px;
  margin-bottom: 8px;
}
.key-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.key-text {
  font-family: monospace;
  padding: 4px 8px;
  background: var(--bg-hover, rgba(0, 0, 0, 0.06));
  border-radius: 4px;
  user-select: all;
  word-break: break-all;
}
.key-hint {
  margin-top: 8px;
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
