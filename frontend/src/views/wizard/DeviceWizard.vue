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
          <el-col v-for="p in PRODUCTS" :key="p.value" :span="6">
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
                :label="`${p.name}${p.model ? ' / ' + p.model : ''}`"
                :value="p.id"
              />
            </el-select>
            <div v-if="!productsLoading && !products.length" class="prod-hint">
              该分类下暂无产品模板，请先在「系统管理 → 产品管理」创建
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
import { listProductsByCategory, type ProductTemplate } from '@/api/product'
import { listSites, type Site } from '@/api/site'

const router = useRouter()
const step = ref(0)
const submitting = ref(false)
const sites = ref<Site[]>([])
const products = ref<ProductTemplate[]>([])
const productsLoading = ref(false)

// 产品类型与后端设备分类字典对齐，value 必须是字面量联合而非 string
type DeviceCategory = 'pcs' | 'inverter' | 'meter' | 'charger'

const PRODUCTS: Array<{ value: DeviceCategory; label: string; desc: string }> = [
  { value: 'pcs', label: 'PCS', desc: '储能变流器' },
  { value: 'inverter', label: 'Inverter', desc: '光伏逆变器' },
  { value: 'meter', label: 'Meter', desc: '电表' },
  { value: 'charger', label: 'Charger', desc: '充电桩' }
]

const form = reactive({
  siteId: undefined as number | undefined,
  category: '' as DeviceCategory | '',
  productId: undefined as number | undefined,
  sn: '',
  name: '',
  protocol: 'modbus' as 'modbus' | 'mqtt'
})

onMounted(async () => {
  try {
    const r = await listSites({ pageNum: 1, pageSize: 100 })
    sites.value = (r.records ?? r.list ?? []) as Site[]
  } catch {
    /* 下拉空态 */
  }
})

/** 进入设备信息步：按所选分类拉产品模板（提交需 productId，后端必填校验） */
async function enterInfo() {
  productsLoading.value = true
  form.productId = undefined
  try {
    products.value = await listProductsByCategory(form.category as DeviceCategory)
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
    await request.post('/devices', {
      siteId: form.siteId,
      productId: form.productId,
      sn: form.sn,
      name: form.name,
      protocol: form.protocol
    })
    ElMessage.success('设备接入成功')
    step.value = 3
  } catch {
    /* error shown by interceptor */
  } finally {
    submitting.value = false
  }
}

function goDevices() {
  router.push('/admin/devices')
}
</script>

<style scoped>
.wizard {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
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
</style>
